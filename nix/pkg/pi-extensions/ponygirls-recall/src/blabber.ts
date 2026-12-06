// Blabber's chat rooms, through the tool `blabber` of the extension ponygirls-blabber, action `search`.
//
// What a search found is knowledge of the membership it was made under: Blabber's extension withholds it from the
// model under another membership or with Blabber disabled. Every reading is therefore marked as forwarded under that
// tool's guard, with the result's own details, in which the extension finds the membership.
import { Type } from 'typebox';
import { Check } from 'typebox/value';
import { errorReason, type RecallHit, type RecallSource, type RegisteredTool, type SourcePlan, type SourceQuery, type SourceReading, type ToolOutcome } from './source.ts';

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
const HEADER = /^rank \d+ · room ([a-z0-9][a-z0-9._-]{0,62})(?: \(this session's room\))? · #(\d{1,15}) (.+), (\d{4}-\d{2}-\d{2}T\d{2}:\d{2}Z)(?:, reply to #\d+)?(?: · excerpt)?$/;
const COUNTED = /^(\d{1,15}) messages? match(?:es)? in all: /;
const NOT_EMBEDDED = / not yet embedded for semantic search/;

interface Found { readonly room: string; readonly seq: number; readonly who: string; readonly time: string; readonly lines: string[] }

/**
 * The tool's `read` takes no room: it shows the room its session is attached to at the time of the call, which may be
 * another one than the hit's by then. So no hit has a read call, and its line says why.
 */
const NO_READ = "no read line: blabber's read takes no room";
function hitOf(found: Found): RecallHit {
  const excerpt = found.lines.length === 0 ? null : found.lines.join('\n');
  return { what: `message #${found.seq} of room ${found.room} (${NO_READ}): ${found.who}, ${found.time}`, excerpt, read: null };
}

/** What stands for an answer in another form: nothing of its text, which is under the tool's guard. */
const UNREAD: SourceReading = { kind: 'failed', reason: 'its answer is not in the form that this adapter reads' };

function read(outcome: ToolOutcome, query: SourceQuery): SourceReading {
  const lines = outcome.text.split('\n');
  const head = HEAD.exec(lines[0]);
  if (head === null) return UNREAD;
  const [, marker, count, mode] = head;
  // A chosen mode is answered in that mode or not read at all.
  if (query.mode !== OWN_DEFAULT && mode !== query.mode) return UNREAD;
  const own = `[blabber ${marker}] `, body = `${marker}| `;
  const found: Found[] = [];
  let total: number | null = null, partial: string | null = null;
  for (const line of lines.slice(1)) {
    if (line.startsWith(body)) {
      const current = found.at(-1);
      if (current === undefined) return UNREAD;
      current.lines.push(line.slice(body.length));
      continue;
    }
    if (!line.startsWith(own)) return UNREAD;
    const said = line.slice(own.length);
    if (said.startsWith('rank ')) {
      const header = HEADER.exec(said);
      if (header === null) return UNREAD;
      found.push({ room: header[1], seq: Number(header[2]), who: header[3], time: header[4], lines: [] });
      continue;
    }
    const counted = COUNTED.exec(said);
    if (counted !== null) total = Number(counted[1]);
    else if (NOT_EMBEDDED.test(said)) partial = said;
  }
  if (found.length !== Number(count)) return UNREAD;
  return { kind: 'hits', hits: found.map(hitOf), total, partial, mode, forwarded: { tool: BLABBER_TOOL, details: outcome.details } };
}

/** The parameters of the tool as its extension registers it: `mode` is one of a list, which the extension narrows to what its server serves. */
const toolParameters = Type.Object({ properties: Type.Object({ mode: Type.Object({ enum: Type.Array(Type.String()) }) }) });

function plan(query: SourceQuery, registered: readonly RegisteredTool[]): SourcePlan {
  const call = (mode: { mode?: string }): SourcePlan => ({
    kind: 'call',
    call: { tool: BLABBER_TOOL, args: { action: 'search', query: query.query, ...mode, limit: query.limit } },
    searched: 'the messages of every room of which the account of this session is a member, archived rooms left out',
  });
  // Without a mode the tool takes its own default, whatever it lists.
  if (query.mode === OWN_DEFAULT) return call({});
  const tool = registered.find(each => each.name === BLABBER_TOOL);
  if (tool === undefined || !Check(toolParameters, tool.parameters)) return { kind: 'not-applicable', reason: `its tool does not say which modes it takes now, so mode ${query.mode} was not asked of it` };
  const taken = tool.parameters.properties.mode.enum;
  // The tool lists lexical until a search of this membership has read what its server serves, and then those modes.
  if (!taken.includes(query.mode)) {
    return { kind: 'not-applicable', reason: `its tool takes mode ${taken.join(', ')} now, not ${query.mode}; it lists the modes its server serves once a search has read them, which a call without a mode does` };
  }
  return call({ mode: query.mode });
}

export const BLABBER: RecallSource = {
  id: 'blabber',
  title: 'Blabber',
  holds: "the messages of the chat rooms of this session's account, in the modes its server serves",
  place: 'remote',
  tools: [BLABBER_TOOL],
  offered: 'the Blabber extension offers it while Blabber is enabled for this session (/blabber enable <room>)',
  abilities: { modes: { lexical: 'lexical', semantic: 'semantic', hybrid: 'hybrid', literal: null }, project: false, dates: false, longestQuery: BLABBER_LONGEST_QUERY },
  ownMode: OWN_DEFAULT,
  plan,
  // An error of the tool is no search result: its extension does not guard it, and it holds nothing of a room.
  read: (outcome, query) => outcome.isError ? { kind: 'failed', reason: errorReason(outcome.text) } : read(outcome, query),
};
