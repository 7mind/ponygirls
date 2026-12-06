import { createHash } from 'node:crypto';
import { closeSync, fstatSync, openSync, readSync, statSync } from 'node:fs';
import { MAX_PAGE_LIMIT, SearchRefusal, runs } from '@ponygirls/pi-search';
import type { SessionFile } from './catalogue.ts';
import { compareInstants, stampOf, type Instant } from './dates.ts';
import { addressOf, groupOf, keyOf, type PartAddress } from './keys.ts';
import { LINE_FEED, linesOf, type Line } from './lines.ts';
import { readEntry, type Body, type PartKind } from './parts.ts';
import {
  ANCHOR_LEAD_SHARE, EXCERPT_CHARACTERS, TOOL_NAME_CHARACTERS, WITHHELD_BYTES, PARTS_AN_ENTRY, PART_BYTES, PROMPT_CHARACTERS, PROMPT_SCAN_BYTES, READ_BYTES_EACH_WAY, RESULT_BYTES,
  type Answer, type Direction, type EntryShown, type Filter, type Found, type Hit, type IndexState, type Listed, type PartShown, type Question, type ReadOut, type Refused, type SessionShown,
} from './question.ts';
import type { Redaction } from './redaction.ts';
import type { PartRead, SessionIndex } from './session-index.ts';
import type { Setting } from './setting.ts';

// What a question finds in an open index. Everything here is synchronous and runs in the question's own process.

/** Whether the time is over in which a question may begin more work that it can leave undone. */
export interface Budget { over(): boolean }

const ELLIPSIS = '…';
const SEPARATOR = ':';
const BLOCK_BYTES = 1 << 16;
const HIGH_SURROGATE = /[\ud800-\udbff]$/;
const LOW_SURROGATE = /^[\udc00-\udfff]/;
const WHITE_SPACE = /\s+/gu;

function stateOf(index: SessionIndex, setting: Setting): IndexState {
  const progress = index.catalogue.progress(setting);
  return { built: index.built(), unread: progress.unread, activityMissing: progress.activityMissing, activityToRemove: progress.activityToRemove, retired: progress.retired };
}

const instant = (text: string | null): Instant | null => text === null ? null : stampOf(text);
const VIEW_CHARACTERS = 16;
/** A key that no document has. */
const NO_KEY = '';

/** A name for the session files that the pages up to one gave: the files, whatever their order. A page after the
 *  first is asked with the name that the page before it gave, and is given where the files that stand before it
 *  now are those: then it repeats none of them, and every other file that matches now stands on it or after it.
 *  What the worker wrote meanwhile ends the pages only where it moved a file across the page's beginning. */
function viewOf(files: Iterable<number>): string {
  const hash = createHash('sha256');
  for (const id of [...files].sort((a, b) => a - b)) hash.update(`${id};`);
  return hash.digest('hex').slice(0, VIEW_CHARACTERS);
}

/** Why a page after the first is not given, or null where it goes on after the pages before it. `before`: the
 *  files that stand before the page now. */
function staleView(asked: { readonly offset: number; readonly view: string | null }, before: readonly number[]): Refused | null {
  if (asked.offset === 0 || (before.length === asked.offset && asked.view === viewOf(before))) return null;
  return { kind: 'refused', reason: asked.view === null ? 'a page after the first needs the view that the page before it gave'
    : 'the sessions that stand before this page are no longer the ones that the earlier pages gave: the index changed since, or the view is not that of the page before; this page would repeat or skip sessions, and the same question from offset 0 gives the pages of the index as it is now' };
}

/** The live session files that a filter leaves. A bound on the start leaves out a session without one. */
function sessionsOf(index: SessionIndex, filter: Filter): SessionFile[] {
  const files = filter.project === null ? index.catalogue.files() : index.catalogue.filesOfProject(filter.project);
  return files.filter((file) => {
    if (filter.session !== null && file.session !== filter.session) return false;
    if (filter.after === null && filter.before === null) return true;
    const started = instant(file.started);
    return started !== null && (filter.after === null || compareInstants(started, filter.after) >= 0) && (filter.before === null || compareInstants(started, filter.before) < 0);
  });
}

/** `width` UTF-16 units of `text` from `lead` units before `at`, with a mark where it was cut. `asWritten`: the
 *  white space is kept, as an exact text needs it; otherwise each run of it is one space, and the excerpt one line. */
function excerptAt(text: string, at: number, width: number, lead: number, asWritten: boolean): string {
  let from = Math.max(0, Math.min(at - lead, text.length - width));
  let to = Math.min(text.length, from + width);
  if (LOW_SURROGATE.test(text.slice(from, from + 1))) from += 1;
  if (HIGH_SURROGATE.test(text.slice(to - 1, to))) to -= 1;
  const piece = text.slice(from, to);
  return `${from > 0 ? ELLIPSIS : ''}${asWritten ? piece : piece.replace(WHITE_SPACE, ' ')}${to < text.length ? ELLIPSIS : ''}`;
}
/** How far before its passage an excerpt begins. */
const EXCERPT_LEAD = Math.floor(EXCERPT_CHARACTERS / 3);

/** The beginning of the first user text of a session file, for a session without a name: found in the file and
 *  given only where it reads back as the text that was indexed under its key. A file that was replaced, or whose
 *  first prompt changed, has none. */
function firstPrompt(index: SessionIndex, file: SessionFile, redaction: Redaction): string | null {
  let descriptor: number;
  try { descriptor = openSync(file.path, 'r'); } catch { return null; }
  try {
    const status = fstatSync(descriptor, { bigint: true });
    if (String(status.dev) !== file.device || String(status.ino) !== file.inode) return null;
    for (const line of linesOf(descriptor, 0, Math.min(file.offset, PROMPT_SCAN_BYTES))) {
      const part = readEntry(line.bytes, redaction).parts.find((candidate) => candidate.kind === 'user');
      if (part === undefined) continue;
      const read = index.read(keyOf({ file: file.id, offset: line.offset, place: part.place }));
      return read === null ? null : excerptAt(read.text.trim(), 0, PROMPT_CHARACTERS, 0, false);
    }
    return null;
  } finally {
    closeSync(descriptor);
  }
}

/** Which file a path names now: its device and its number there, as the catalogue holds them of each session file. */
export interface FileIdentity { readonly device: string; readonly inode: string }
/** The identity of the file at a path, or null where there is none. */
export function identityOfFile(path: string | null): FileIdentity | null {
  if (path === null) return null;
  try {
    const status = statSync(path, { bigint: true });
    return { device: String(status.dev), inode: String(status.ino) };
  } catch { return null; }
}

/** What a question needs beside the index: the rules of redaction, and which file is that of the session that
 *  asks. The file, not the session's id, which a second file may have too, and not its path, which may be written
 *  in more than one way. */
export interface Asking { readonly index: SessionIndex; readonly redaction: Redaction; readonly own: FileIdentity | null }

/** Whether a session file is that of the session that asks. */
const isOwn = (asking: Asking, file: SessionFile): boolean => asking.own !== null && file.device === asking.own.device && file.inode === asking.own.inode;

function shown(asking: Asking, file: SessionFile): SessionShown {
  // A name is what a user typed: it is redacted as every text is, and a name that the rules cannot read is none.
  const name = file.name === null ? null : asking.redaction.text(file.name);
  return {
    session: file.session, name, prompt: name === null ? firstPrompt(asking.index, file, asking.redaction) : null, started: file.started, lastEntry: file.lastEntry,
    bytes: file.size, project: file.project, origin: file.origin, governing: file.governing, own: isOwn(asking, file),
  };
}

// ----------------------------------------------------------------------------------------------------------- find

/** A session's best passage in one index. `at`: where in the part's text, once it is read back, the passage is. */
interface Passage { readonly file: SessionFile; readonly key: string; readonly at: (read: PartRead) => number }
type Next = { readonly kind: 'session'; readonly passage: Passage } | { readonly kind: 'exhausted' } | { readonly kind: 'over' };
/** The sessions of some groups that match in one index, each once, in the order of their best passages. */
interface Stream { next(budget: Budget): Next }

/** One way to search: by words or by an exact text. */
interface Search {
  /** The sessions that match in each index, where one statement of the engine tells them; null where they are
   *  only known as they are found. */
  matching(): Readonly<Record<Body, ReadonlySet<string>>> | null;
  stream(body: Body, files: ReadonlyMap<string, SessionFile>): Stream;
  /** How many parts of a session match beside the one shown; null where the budget is over. */
  more(passage: Passage, body: Body, budget: Budget): { conversation: number; activity: number } | null;
  /** Candidates not compared; candidates whose text could not be read back; and those of both in sessions that are no hit. */
  unchecked(): number;
  unreadable(): number;
  undecided(): number;
}

const fileOfKey = (key: string): string => {
  const address = addressOf(key);
  if (address === null) throw new Error('the index holds a key that names no part');
  return groupOf(address.file);
};

/** By words. One statement of the engine an index names every part that matches (`wordKeys`): from those come
 *  the sessions that match, their count, and how many parts of each do. Their order needs the ranking: the engine
 *  ranks chunks, and a search narrowed to some sessions is the search of all with the others left out, in the same
 *  order. So the first chunk of each session in the ranking is found by asking for the best chunks of the sessions
 *  not found yet, again and again: every call finds at least one more session. */
function wordSearch(index: SessionIndex, query: string, files: ReadonlyMap<string, SessionFile>): Search {
  const words = runs(query).map((word) => word.toLowerCase());
  /** The first of the query's words in the chunk that matched, or the chunk's beginning. */
  const at = (start: number, length: number) => (read: PartRead): number => {
    const lowered = read.text.slice(start, start + length).toLowerCase();
    const found = words.map((word) => lowered.indexOf(word)).filter((position) => position >= 0);
    return start + (found.length === 0 ? 0 : Math.min(...found));
  };
  const first = { limit: MAX_PAGE_LIMIT, offset: 0 };
  /** How many parts of each session match, in one index. */
  const parts = (body: Body): Map<string, number> => {
    const counts = new Map<string, number>();
    for (const key of index[body].wordKeys(query, { kind: 'groups', groups: new Set(files.keys()) })) {
      const group = fileOfKey(key);
      counts.set(group, (counts.get(group) ?? 0) + 1);
    }
    return counts;
  };
  const matched: Readonly<Record<Body, Map<string, number>>> = { conversation: parts('conversation'), activity: parts('activity') };
  return {
    matching: () => ({ conversation: new Set(matched.conversation.keys()), activity: new Set(matched.activity.keys()) }),
    stream(body, scope) {
      const remaining = new Set(scope.keys());
      const found: Passage[] = [];
      return {
        next(budget) {
          for (;;) {
            const passage = found.shift();
            if (passage !== undefined) return { kind: 'session', passage };
            if (remaining.size === 0) return { kind: 'exhausted' };
            if (budget.over()) return { kind: 'over' };
            const page = index[body].words(query, { kind: 'groups', groups: remaining }, first);
            for (const hit of page.hits) {
              const group = fileOfKey(hit.key);
              const file = scope.get(group);
              if (file === undefined || !remaining.delete(group)) continue;
              found.push({ file, key: hit.key, at: at(hit.start, hit.length) });
            }
            // The index changed under the question: sessions that matched a moment ago have no chunk now.
            if (found.length === 0) return { kind: 'exhausted' };
          }
        },
      };
    },
    more(passage, body) {
      const group = groupOf(passage.file.id);
      const [conversation, activity] = [matched.conversation.get(group) ?? 0, matched.activity.get(group) ?? 0];
      return body === 'conversation' ? { conversation: conversation - 1, activity } : { conversation, activity: activity - 1 };
    },
    unchecked: () => 0,
    unreadable: () => 0,
    undecided: () => 0,
  };
}

/** The index cannot name the documents that may hold this literal: it is too short, too long, or half a character. */
class Unnarrowed extends Error {}

const byAddress = (a: PartAddress, b: PartAddress): number => a.offset - b.offset || a.place - b.place;
/** Newest first by their start, a session without one last; then by the file's id. */
const byStartDescending = (a: SessionFile, b: SessionFile): number => {
  const [x, y] = [instant(a.started), instant(b.started)];
  return x === null ? (y === null ? a.id - b.id : 1) : y === null ? -1 : compareInstants(y, x) || a.id - b.id;
};

/** By an exact text. The index names candidates, of which each is compared with its text read back. A session's
 *  passage is its first part in the file that holds the text; the sessions come newest first. */
function literalSearch(index: SessionIndex, literal: string, files: ReadonlyMap<string, SessionFile>): Search {
  const candidates = (body: Body): Map<string, PartAddress[]> => {
    const answer = index[body].literalCandidates(literal, { kind: 'groups', groups: new Set(files.keys()) });
    if (answer.kind !== 'narrowed') throw new Unnarrowed();
    const byFile = new Map<string, PartAddress[]>();
    for (const key of answer.keys) {
      const address = addressOf(key);
      if (address === null) continue;
      const group = groupOf(address.file);
      const held = byFile.get(group);
      if (held === undefined) byFile.set(group, [address]); else held.push(address);
    }
    for (const addresses of byFile.values()) addresses.sort(byAddress);
    return byFile;
  };
  const named: Readonly<Record<Body, Map<string, PartAddress[]>>> = { conversation: candidates('conversation'), activity: candidates('activity') };
  /** Each candidate that was compared: its text holds the literal, or lacks it, or could not be read back, which
   *  says neither. And the sessions with a candidate that holds it. */
  const compared = new Map<string, 'holds' | 'lacks' | 'unreadable'>();
  const confirmedSessions = new Set<string>();
  const compare = (address: PartAddress): 'holds' | 'lacks' | 'unreadable' => {
    const key = keyOf(address);
    const known = compared.get(key);
    if (known !== undefined) return known;
    const read = index.read(key);
    const outcome = read === null ? 'unreadable' : read.text.includes(literal) ? 'holds' : 'lacks';
    compared.set(key, outcome);
    if (outcome === 'holds') confirmedSessions.add(groupOf(address.file));
    return outcome;
  };
  const candidatesOf = function* (): Generator<readonly [string, PartAddress]> {
    for (const body of [named.conversation, named.activity]) for (const [group, addresses] of body) for (const address of addresses) yield [group, address];
  };
  const counted = (which: (group: string, outcome: 'holds' | 'lacks' | 'unreadable' | undefined) => boolean): number => {
    let count = 0;
    for (const [group, address] of candidatesOf()) if (which(group, compared.get(keyOf(address)))) count += 1;
    return count;
  };
  const whereIn = (read: PartRead): number => Math.max(0, read.text.indexOf(literal));
  /** How many of a session's candidates in one index hold the literal; null where that is not known: the budget
   *  ended the comparing, or a candidate's text could not be read back. */
  const confirmed = (body: Body, file: SessionFile, budget: Budget): number | null => {
    let count = 0;
    for (const address of named[body].get(groupOf(file.id)) ?? []) {
      if (!compared.has(keyOf(address)) && budget.over()) return null;
      const outcome = compare(address);
      if (outcome === 'unreadable') return null;
      if (outcome === 'holds') count += 1;
    }
    return count;
  };
  return {
    matching: () => null,
    stream(body, scope) {
      const order = [...named[body].keys()].flatMap((group) => { const file = scope.get(group); return file === undefined ? [] : [file]; }).sort(byStartDescending);
      let at = 0;
      let within = 0;
      return {
        next(budget) {
          for (; at < order.length; at += 1, within = 0) {
            const file = order[at];
            if (file === undefined) break;
            const addresses = named[body].get(groupOf(file.id)) ?? [];
            for (; within < addresses.length; within += 1) {
              const address = addresses[within];
              if (address === undefined) break;
              if (!compared.has(keyOf(address)) && budget.over()) return { kind: 'over' };
              if (compare(address) !== 'holds') continue;
              at += 1;
              within = 0;
              return { kind: 'session', passage: { file, key: keyOf(address), at: whereIn } };
            }
          }
          return { kind: 'exhausted' };
        },
      };
    },
    more(passage, body, budget) {
      const conversation = confirmed('conversation', passage.file, budget);
      const activity = conversation === null ? null : confirmed('activity', passage.file, budget);
      if (conversation === null || activity === null) return null;
      return body === 'conversation' ? { conversation: conversation - 1, activity } : { conversation, activity: activity - 1 };
    },
    unchecked: () => counted((_group, outcome) => outcome === undefined),
    unreadable: () => counted((_group, outcome) => outcome === 'unreadable'),
    undecided: () => counted((group, outcome) => (outcome === undefined || outcome === 'unreadable') && !confirmedSessions.has(group)),
  };
}

function refusalOf(error: SearchRefusal): string {
  switch (error.reason.kind) {
    case 'no-word': return 'the query has no word: a word is a run of letters or digits';
    case 'query-too-long': return `the query is longer than ${error.reason.limit} characters`;
    case 'word-too-long': return `a word of the query is longer than ${error.reason.limit} bytes`;
    default: return error.message;
  }
}

/** One hit a session: the sessions that match in the conversation, in the order of their best passages, then
 *  those that match in the activity only, in theirs. The page is filled first, then what is said of its hits,
 *  then, where the sessions are not known at once, they are counted to the end, each as far as the budget goes.
 *  Everything is read from one state of each index: what the worker writes meanwhile is not seen. */
export function find(asking: Asking, question: Extract<Question, { kind: 'find' }>, budget: Budget): Found | Refused {
  const { index } = asking;
  // The order of a question's reads, the same in `list` and `read`: how far the index is, then the session
  // files, then the indices. The worker registers a file, puts its parts into an index and only then notes in
  // the catalogue that it read so far. So what the first read says was read is in what the later reads find;
  // where the worker goes on meanwhile, the question may find more than it says is there, never less.
  const state = stateOf(index, question.setting);
  // An index that is not built (its texts were made under other rules than this reader's, or the engine emptied
  // it) is not searched: its documents may be of texts that the rules of now leave out, and a search would say
  // of each such text whether it holds the words asked for. The answer says that the index is not built.
  const eligible = state.built ? sessionsOf(index, question.filter) : [];
  return index.conversation.read(() => index.activity.read(() => {
    // A read transaction reads the state that its first statement finds: both are begun here, before anything is searched.
    for (const body of [index.conversation, index.activity]) body.digestOf(NO_KEY);
    return findIn(asking, question, budget, eligible, state);
  }));
}

function findIn(asking: Asking, question: Extract<Question, { kind: 'find' }>, budget: Budget, eligible: readonly SessionFile[], state: IndexState): Found | Refused {
  const { index } = asking;
  const files = new Map(eligible.map((file) => [groupOf(file.id), file]));
  try {
    const search = question.mode === 'words' ? wordSearch(index, question.query, files) : literalSearch(index, question.query, files);
    const wanted = question.offset + question.limit;
    const page: Array<{ readonly passage: Passage; readonly body: Body }> = [];
    const only = (groups: Iterable<string>): Map<string, SessionFile> => new Map([...groups].flatMap((group) => { const file = files.get(group); return file === undefined ? [] : [[group, file] as const]; }));
    const hitOf = (passage: Passage, body: Body, more: Hit['more']): Hit => {
      const read = index.read(passage.key);
      if (read === null) return { session: shown(asking, passage.file), body, place: passage.key, kind: null, excerpt: null, more };
      const at = passage.at(read);
      // An exact text is shown as it is written, white space too, and whole where the excerpt is long enough for it.
      const excerpt = question.mode === 'literal'
        ? excerptAt(read.text, at, EXCERPT_CHARACTERS, Math.min(EXCERPT_LEAD, Math.max(0, EXCERPT_CHARACTERS - question.query.length)), true)
        : excerptAt(read.text, at, EXCERPT_CHARACTERS, EXCERPT_LEAD, false);
      return { session: shown(asking, passage.file), body, place: [passage.key, at].join(SEPARATOR), kind: read.kind, excerpt, more };
    };
    /** The files that stand before the page, and whether the budget ended the search before they were all known. */
    const paged = (before: readonly number[], cut: boolean): { readonly stale: Refused | null; readonly view: string } => {
      // Nothing is shown of a page whose beginning was not reached in time: it is neither given nor refused.
      if (cut && before.length < question.offset) return { stale: null, view: question.view ?? viewOf([]) };
      return { stale: staleView(question, before), view: viewOf([...before, ...page.map(({ passage }) => passage.file.id)]) };
    };
    const known = search.matching();
    if (known !== null) {
      // The sessions are known: only those of the page are ranked, and an index whose sessions all stand before
      // the page is not ranked at all.
      const bodies: ReadonlyArray<readonly [Body, Map<string, SessionFile>]> = [
        ['conversation', only(known.conversation)], ['activity', only([...known.activity].filter((group) => !known.conversation.has(group)))]];
      const before: number[] = [];
      let cut = false;
      for (const [body, matching] of bodies) {
        if (page.length === question.limit) break;
        // All of them stand before the page, in whatever order.
        if (question.offset >= before.length + matching.size) { for (const file of matching.values()) before.push(file.id); continue; }
        const stream = search.stream(body, matching);
        while (page.length < question.limit) {
          const next = stream.next(budget);
          if (next.kind === 'over') cut = true;
          if (next.kind !== 'session') break;
          if (before.length < question.offset) before.push(next.passage.file.id); else page.push({ passage: next.passage, body });
        }
        if (cut) break;
      }
      const { stale, view } = paged(before, cut);
      if (stale !== null) return stale;
      const hits = page.map(({ passage, body }) => hitOf(passage, body, search.more(passage, body, budget)));
      const ownAmong = bodies.some(([, matching]) => [...matching.values()].some((file) => isOwn(asking, file)));
      return { kind: 'found', hits, sessions: bodies[0][1].size + bodies[1][1].size, ownAmong, exact: true, view, cut, unchecked: 0, unreadable: 0, undecided: 0, state };
    }
    /** The sessions that match, in their order. */
    const matched = new Set<string>();
    const take = (stream: Stream, body: Body, enough: () => boolean): 'enough' | 'exhausted' | 'over' => {
      for (;;) {
        if (enough()) return 'enough';
        const next = stream.next(budget);
        if (next.kind !== 'session') return next.kind;
        matched.add(groupOf(next.passage.file.id));
        if (matched.size > question.offset && page.length < question.limit) page.push({ passage: next.passage, body });
      }
    };
    const activityOnly = (): Stream => search.stream('activity', new Map([...files].filter(([group]) => !matched.has(group))));
    const pageFull = (): boolean => matched.size >= wanted;
    const never = (): boolean => false;
    const conversation = search.stream('conversation', files);
    let activity: Stream | null = null;
    let last = take(conversation, 'conversation', pageFull);
    let conversationDone = last === 'exhausted';
    if (conversationDone) { activity = activityOnly(); last = take(activity, 'activity', pageFull); }
    let activityDone = activity !== null && last === 'exhausted';
    const cut = last === 'over';
    const { stale, view } = paged([...matched].slice(0, question.offset).flatMap((group) => { const file = files.get(group); return file === undefined ? [] : [file.id]; }), cut);
    if (stale !== null) return stale;
    // What is said of the page's hits comes before the counting, which takes what is left of the budget.
    const said = page.map(({ passage, body }) => search.more(passage, body, budget));
    if (!conversationDone) conversationDone = take(conversation, 'conversation', never) === 'exhausted';
    if (conversationDone && !activityDone) activityDone = take(activity ?? activityOnly(), 'activity', never) === 'exhausted';
    const undecided = search.undecided();
    return {
      kind: 'found', hits: page.map(({ passage, body }, at) => hitOf(passage, body, said[at] ?? null)), sessions: matched.size,
      ownAmong: [...matched].some((group) => { const file = files.get(group); return file !== undefined && isOwn(asking, file); }),
      // A candidate that was not compared, or could not be read back, in a session that is no hit may be one more session.
      exact: conversationDone && activityDone && undecided === 0, view, cut, unchecked: search.unchecked(), unreadable: search.unreadable(), undecided, state,
    };
  } catch (error) {
    if (error instanceof SearchRefusal) return { kind: 'refused', reason: refusalOf(error) };
    if (error instanceof Unnarrowed) return { kind: 'refused', reason: 'an exact text must have at least three characters and at most 1,024, and no half of a character pair' };
    throw error;
  }
}

// ----------------------------------------------------------------------------------------------------------- list

/** Newest first by the last entry read, or by the start where no entry had a time; then by the file's id. */
const byLastEntryDescending = (a: SessionFile, b: SessionFile): number => {
  const [x, y] = [instant(a.lastEntry) ?? instant(a.started), instant(b.lastEntry) ?? instant(b.started)];
  return x === null ? (y === null ? a.id - b.id : 1) : y === null ? -1 : compareInstants(y, x) || a.id - b.id;
};

export function list(asking: Asking, question: Extract<Question, { kind: 'list' }>): Listed | Refused {
  const { index } = asking;
  // How far the index is before the session files, as in `find`.
  const state = stateOf(index, question.setting);
  const files = sessionsOf(index, question.filter).sort(byLastEntryDescending);
  const page = files.slice(question.offset, question.offset + question.limit);
  const before = files.slice(0, question.offset).map((file) => file.id);
  return staleView(question, before) ?? {
    kind: 'listed', sessions: page.map((file) => shown(asking, file)), total: files.length, ownAmong: files.some((file) => isOwn(asking, file)), view: viewOf([...before, ...page.map((file) => file.id)]), state,
  };
}

// ----------------------------------------------------------------------------------------------------------- read

function byteAt(descriptor: number, position: number): number | null {
  const one = Buffer.alloc(1);
  return readSync(descriptor, one, 0, 1, position) === 1 ? one.readUInt8(0) : null;
}

/** The byte of the last line feed before `before`, or -1. */
function lineFeedBefore(descriptor: number, before: number): number {
  const block = Buffer.alloc(BLOCK_BYTES);
  for (let end = before; end > 0;) {
    const size = Math.min(block.length, end);
    const read = readSync(descriptor, block, 0, size, end - size);
    const at = block.subarray(0, read).lastIndexOf(LINE_FEED);
    if (at >= 0) return end - size + at;
    end -= size;
  }
  return -1;
}

/** The lines that end before `end`, which is where a line begins: the last one first. */
function* linesBefore(descriptor: number, end: number): Generator<Line> {
  for (let lineEnd = end; lineEnd > 0;) {
    const start = lineFeedBefore(descriptor, lineEnd - 1) + 1;
    const bytes = Buffer.alloc(lineEnd - 1 - start);
    readSync(descriptor, bytes, 0, bytes.length, start);
    yield { offset: start, end: lineEnd, bytes };
    lineEnd = start;
  }
}

const bytesOf = (text: string): number => Buffer.byteLength(text, 'utf8');

/** A piece of a text within a number of bytes of UTF-8, at boundaries of characters: from `from` on (a position
 *  in UTF-16 units, moved back off the second half of a pair), with what is left out before it and after it. */
function window(text: string, from: number, bytes: number): { text: string; skippedBytes: number; cutBytes: number } {
  const start = LOW_SURROGATE.test(text.slice(from, from + 1)) && from > 0 ? from - 1 : from;
  const rest = text.slice(start);
  let kept = 0;
  let units = 0;
  for (const character of rest) {
    const size = bytesOf(character);
    if (kept + size > bytes) break;
    kept += size;
    units += character.length;
  }
  return { text: rest.slice(0, units), skippedBytes: bytesOf(text.slice(0, start)), cutBytes: bytesOf(rest) - kept };
}

const cutOf = (kind: PartKind): number => kind === 'result' ? RESULT_BYTES : PART_BYTES;

/** Which part of an entry a place names, and where in it the passage is. */
interface Anchor { readonly part: number; readonly at: number }

/** An entry as it is shown within `bytes` of text: its parts in their order, each cut at its bound, as many as the
 *  bound of parts and the bytes allow. The part that the place names is taken first, around its passage, so it is
 *  there whatever stands before it; then the parts after it, then those before it. Null for an entry without a part. */
function entryShown(file: SessionFile, line: Line, redaction: Redaction, entryAsked: boolean, anchor: Anchor | null, bytes: number): { entry: EntryShown; bytes: number } | null {
  const read = readEntry(line.bytes, redaction);
  const place = [file.id, line.offset].join(SEPARATOR);
  const timestamp = read.timestamp === undefined ? null : read.timestamp;
  if (read.withheld !== null) {
    // A tool result that its tool guards: its place in the session is shown, and of its text nothing. The name is a text of the file as any other.
    const tool = (redaction.text(read.withheld) ?? '').slice(0, TOOL_NAME_CHARACTERS);
    return { entry: { place, timestamp, parts: [], partsLeftOut: 0, asked: entryAsked, withheld: tool }, bytes: WITHHELD_BYTES };
  }
  if (read.parts.length === 0) return null;
  const asked = anchor === null ? -1 : read.parts.findIndex((part) => part.place === anchor.part);
  const order = asked < 0 ? read.parts.map((_part, at) => at)
    : [asked, ...read.parts.map((_part, at) => at).filter((at) => at > asked), ...read.parts.map((_part, at) => at).filter((at) => at < asked).reverse()];
  const taken = new Map<number, PartShown>();
  let left = bytes;
  for (const at of order) {
    const part = read.parts[at];
    if (part === undefined || taken.size === PARTS_AN_ENTRY || left <= 0) break;
    const share = Math.min(cutOf(part.kind), left);
    // Of the asked part, the passage: it begins a quarter of the part's share before the place, so that it is in what is shown.
    const from = at === asked && anchor !== null ? Math.max(0, Math.min(anchor.at, part.text.length) - Math.floor(share * ANCHOR_LEAD_SHARE)) : 0;
    const piece = window(part.text, from, share);
    taken.set(at, { kind: part.kind, ...piece, asked: at === asked });
    left -= bytesOf(piece.text);
  }
  const parts = [...taken].sort(([a], [b]) => a - b).map(([, part]) => part);
  return {
    entry: { place, timestamp, parts, partsLeftOut: read.parts.length - parts.length, asked: entryAsked, withheld: null },
    bytes: bytes - left,
  };
}

const PLACE = /^(0|[1-9][0-9]*):(0|[1-9][0-9]*)(?::(0|[1-9][0-9]*)(?::(0|[1-9][0-9]*))?)?$/;

/** The entries of a session around a place: those before it and those from it on, each way within the bound of
 *  bytes. An entry is shown whole (as far as its own cuts go) or not at all, but for the first of each way, which
 *  is cut to the bound where it is larger: so reading on always moves, and no way gives more than its bound. */
export function read(asking: Asking, question: Extract<Question, { kind: 'read' }>): ReadOut | Refused {
  const { index, redaction } = asking;
  const state = stateOf(index, question.setting);
  let file: SessionFile | undefined;
  let offset = 0;
  /** The part of a hit and where in it the passage is; null where the place names an entry only. */
  let anchor: Anchor | null = null;
  /** The place names an entry that the question asked for, and it is marked as such. */
  let entryAsked = false;
  /** The place is a hit's, and the passage of that hit is no longer in the file as it was indexed: nothing is marked. */
  let passageGone = false;
  let direction: Direction = question.direction;
  if (question.place !== null) {
    const match = PLACE.exec(question.place);
    if (match === null) return { kind: 'refused', reason: 'a place is what a hit of find gives, or what read gives to read on' };
    // A place names its file: one row of the catalogue is read, not all.
    const named = index.catalogue.file(Number(match[1]));
    file = named !== null && named.session === question.session ? named : undefined;
    offset = Number(match[2]);
    if (match[3] !== undefined) {
      // A place that names a part is a key of the index: the part is the passage of a hit only where the key
      // still reads back, which is where its text in the file is the text that was indexed.
      if (index.read(keyOf({ file: Number(match[1]), offset, place: Number(match[3]) })) === null) passageGone = true;
      else anchor = { part: Number(match[3]), at: match[4] === undefined ? 0 : Number(match[4]) };
    }
    entryAsked = !passageGone;
  } else {
    file = index.catalogue.files().filter((candidate) => candidate.session === question.session).sort(byLastEntryDescending)[0];
    if (direction === 'around') direction = 'after';
  }
  if (file === undefined) return { kind: 'refused', reason: question.place === null ? 'the index holds no session of this id' : 'the place is not in a session of this id that the index holds' };
  const held = file;

  let descriptor: number;
  try { descriptor = openSync(held.path, 'r'); } catch { return { kind: 'refused', reason: 'the session\'s file can no longer be opened' }; }
  try {
    const status = fstatSync(descriptor, { bigint: true });
    if (String(status.dev) !== held.device || String(status.ino) !== held.inode) return { kind: 'refused', reason: 'the session\'s file was replaced since it was indexed; the index reads it again' };
    const size = Number(status.size);
    if (offset > size || (offset > 0 && byteAt(descriptor, offset - 1) !== LINE_FEED)) return { kind: 'refused', reason: passageGone ? 'the passage of that hit is no longer in the session file as it was indexed, and no entry begins at its place now' : 'no entry of the session begins at this place' };

    /** The entries of one way, in the order they are met, until the next would pass the bound; and where that next one is. */
    const way = (lines: Iterable<Line>, anchored: boolean): { entries: EntryShown[]; consumed: number | null; next: number | null } => {
      const entries: EntryShown[] = [];
      let bytes = 0;
      let consumed: number | null = null;
      for (const line of lines) {
        const asked = anchored && entryAsked && line.offset === offset;
        const whole = entryShown(held, line, redaction, asked, asked ? anchor : null, Number.MAX_SAFE_INTEGER);
        if (whole !== null) {
          if (entries.length > 0 && bytes + whole.bytes > READ_BYTES_EACH_WAY) return { entries, consumed, next: line.offset };
          const fitted = whole.bytes > READ_BYTES_EACH_WAY ? entryShown(held, line, redaction, asked, asked ? anchor : null, READ_BYTES_EACH_WAY) : whole;
          if (fitted !== null) { entries.push(fitted.entry); bytes += fitted.bytes; }
        }
        consumed = line.offset;
      }
      return { entries, consumed, next: null };
    };
    const before = direction === 'after' ? null : way(linesBefore(descriptor, offset), false);
    const after = direction === 'before' ? null : way(linesOf(descriptor, offset, size), true);
    // Before: what was passed over or shown ends at the earliest line met; reading on begins there, unless it is the file's first.
    const earlier = before === null ? (offset === 0 ? null : offset) : before.consumed === null ? (offset === 0 ? null : offset) : before.consumed === 0 ? null : before.consumed;
    const later = after === null ? (offset >= size || lineFeedBefore(descriptor, size) < offset ? null : offset) : after.next;
    const place = (at: number | null): string | null => at === null ? null : [held.id, at].join(SEPARATOR);
    return { kind: 'read', session: shown(asking, held), passageGone, entries: [...(before === null ? [] : [...before.entries].reverse()), ...(after === null ? [] : after.entries)], earlier: place(earlier), later: place(later), state };
  } finally {
    closeSync(descriptor);
  }
}

export function answer(asking: Asking, question: Question, budget: Budget): Answer {
  switch (question.kind) {
    case 'find': return find(asking, question, budget);
    case 'list': return list(asking, question);
    case 'read': return read(asking, question);
  }
}
