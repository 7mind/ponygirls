// Blabber's chat rooms, through the tool `blabber` of the extension ponygirls-blabber, action `search`.
import { errorReason, type RecallSource, type SourceQuery, type SourceReading } from './source.ts';

export const BLABBER_TOOL = 'blabber';
/** The longest query the tool takes, in UTF-16 units. */
export const BLABBER_LONGEST_QUERY = 2_048;
/** The mode asked for where the caller chose none: no `mode` argument, so that the tool takes its own default. */
const OWN_DEFAULT = 'default';

function read(_text: string, _query: SourceQuery): SourceReading {
  return { kind: 'unreadable' };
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
