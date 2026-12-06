import { closeSync, fstatSync, openSync, readSync } from 'node:fs';
import { MAX_PAGE_LIMIT, SearchRefusal, runs, type SearchIndex } from '@ponygirls/pi-search';
import type { SessionFile } from './catalogue.ts';
import { addressOf, groupOf, keyOf, type PartAddress } from './keys.ts';
import { LINE_FEED, linesOf, type Line } from './lines.ts';
import { readEntry, type Body, type PartKind } from './parts.ts';
import {
  EXCERPT_CHARACTERS, PARTS_AN_ENTRY, PART_BYTES, PROMPT_CHARACTERS, PROMPT_SCAN_BYTES, READ_BYTES_EACH_WAY, RESULT_BYTES,
  type Answer, type Direction, type EntryShown, type Filter, type Found, type Hit, type IndexState, type Listed, type PartShown, type Question, type ReadOut, type Refused, type SessionShown,
} from './question.ts';
import type { Redaction } from './redaction.ts';
import type { PartRead, SessionIndex } from './session-index.ts';
import type { Setting } from './setting.ts';

// What a question finds in an open index. Everything here is synchronous and runs in the question's own thread.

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

const instant = (text: string | null): number | null => {
  if (text === null) return null;
  const parsed = Date.parse(text);
  return Number.isNaN(parsed) ? null : parsed;
};

/** The live session files that a filter leaves. A bound on the start leaves out a session without one. */
function sessionsOf(index: SessionIndex, filter: Filter): SessionFile[] {
  const files = filter.project === null ? index.catalogue.files() : index.catalogue.filesOfProject(filter.project);
  return files.filter((file) => {
    if (filter.session !== null && file.session !== filter.session) return false;
    if (filter.after === null && filter.before === null) return true;
    const started = instant(file.started);
    return started !== null && (filter.after === null || started >= filter.after) && (filter.before === null || started < filter.before);
  });
}

/** `width` UTF-16 units of `text` around `at`, in one line, with a mark where it was cut. */
function excerptAt(text: string, at: number, width: number): string {
  let from = Math.max(0, Math.min(at - Math.floor(width / 3), text.length - width));
  let to = Math.min(text.length, from + width);
  if (LOW_SURROGATE.test(text.slice(from, from + 1))) from += 1;
  if (HIGH_SURROGATE.test(text.slice(to - 1, to))) to -= 1;
  return `${from > 0 ? ELLIPSIS : ''}${text.slice(from, to).replace(WHITE_SPACE, ' ')}${to < text.length ? ELLIPSIS : ''}`;
}

/** The beginning of the first user text of a session file, for a session without a name. */
function firstPrompt(file: SessionFile, redaction: Redaction): string | null {
  let descriptor: number;
  try { descriptor = openSync(file.path, 'r'); } catch { return null; }
  try {
    for (const line of linesOf(descriptor, 0, Math.min(file.offset, PROMPT_SCAN_BYTES))) {
      const part = readEntry(line.bytes, redaction).parts.find((candidate) => candidate.kind === 'user');
      if (part !== undefined) return excerptAt(part.text.trim(), 0, PROMPT_CHARACTERS);
    }
    return null;
  } finally {
    closeSync(descriptor);
  }
}

function shown(file: SessionFile, redaction: Redaction): SessionShown {
  return {
    session: file.session, name: file.name, prompt: file.name === null ? firstPrompt(file, redaction) : null, started: file.started, lastEntry: file.lastEntry,
    bytes: file.size, project: file.project, origin: file.origin, governing: file.governing,
  };
}

// ----------------------------------------------------------------------------------------------------------- find

/** A session's best passage in one index. */
interface Passage { readonly file: SessionFile; readonly key: string; readonly excerpt: (read: PartRead) => string }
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
  unchecked(): number;
  unreadable(): number;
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
  const excerpt = (start: number, length: number) => (read: PartRead): string => {
    const chunk = read.text.slice(start, start + length);
    const lowered = chunk.toLowerCase();
    const found = words.map((word) => lowered.indexOf(word)).filter((at) => at >= 0);
    return excerptAt(read.text, start + (found.length === 0 ? 0 : Math.min(...found)), EXCERPT_CHARACTERS);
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
              found.push({ file, key: hit.key, excerpt: excerpt(hit.start, hit.length) });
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
  };
}

/** The index cannot name the documents that may hold this literal: it is too short, too long, or half a character. */
class Unnarrowed extends Error {}

const byAddress = (a: PartAddress, b: PartAddress): number => a.offset - b.offset || a.place - b.place;
/** Newest first by their start, a session without one last; then by the file's id. */
const byStartDescending = (a: SessionFile, b: SessionFile): number => {
  const [x, y] = [instant(a.started), instant(b.started)];
  return x === y ? a.id - b.id : x === null ? 1 : y === null ? -1 : y - x;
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
  /** Each candidate that was compared, with whether its text holds the literal; and the sessions with one that does. */
  const compared = new Map<string, boolean>();
  const confirmedSessions = new Set<string>();
  let unreadable = 0;
  const holds = (address: PartAddress): boolean => {
    const key = keyOf(address);
    const known = compared.get(key);
    if (known !== undefined) return known;
    const read = index.read(key);
    if (read === null) unreadable += 1;
    const held = read !== null && read.text.includes(literal);
    compared.set(key, held);
    if (held) confirmedSessions.add(groupOf(address.file));
    return held;
  };
  /** The candidates not compared in sessions of which none is known to hold the literal: each could be a session
   *  that the answer lacks. What is left of a session that is a hit already changes no answer. */
  const unchecked = (): number => {
    let count = 0;
    for (const body of [named.conversation, named.activity]) {
      for (const [group, addresses] of body) {
        if (!confirmedSessions.has(group)) count += addresses.filter((address) => !compared.has(keyOf(address))).length;
      }
    }
    return count;
  };
  const excerpt = (read: PartRead): string => excerptAt(read.text, Math.max(0, read.text.indexOf(literal)), EXCERPT_CHARACTERS);
  /** How many of a session's candidates in one index hold the literal; null where the budget ends the comparing. */
  const confirmed = (body: Body, file: SessionFile, budget: Budget): number | null => {
    let count = 0;
    for (const address of named[body].get(groupOf(file.id)) ?? []) {
      if (!compared.has(keyOf(address)) && budget.over()) return null;
      if (holds(address)) count += 1;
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
              if (!holds(address)) continue;
              at += 1;
              within = 0;
              return { kind: 'session', passage: { file, key: keyOf(address), excerpt } };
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
    unchecked,
    unreadable: () => unreadable,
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
 *  then, where the sessions are not known at once, they are counted to the end, each as far as the budget goes. */
export function find(index: SessionIndex, redaction: Redaction, question: Extract<Question, { kind: 'find' }>, budget: Budget): Found | Refused {
  const files = new Map(sessionsOf(index, question.filter).map((file) => [groupOf(file.id), file]));
  const state = stateOf(index, question.setting);
  try {
    const search = question.mode === 'words' ? wordSearch(index, question.query, files) : literalSearch(index, question.query, files);
    const wanted = question.offset + question.limit;
    const page: Array<{ readonly passage: Passage; readonly body: Body }> = [];
    const only = (groups: Iterable<string>): Map<string, SessionFile> => new Map([...groups].flatMap((group) => { const file = files.get(group); return file === undefined ? [] : [[group, file] as const]; }));
    let sessions: number;
    let exact: boolean;
    let cut = false;
    const known = search.matching();
    if (known !== null) {
      // The sessions are known: only those of the page are ranked, and an index whose sessions all stand before
      // the page is not ranked at all.
      const bodies: ReadonlyArray<readonly [Body, Map<string, SessionFile>]> = [
        ['conversation', only(known.conversation)], ['activity', only([...known.activity].filter((group) => !known.conversation.has(group)))]];
      let position = 0;
      for (const [body, matching] of bodies) {
        if (question.offset >= position + matching.size || page.length === question.limit) { position += matching.size; continue; }
        const stream = search.stream(body, matching);
        while (page.length < question.limit) {
          const next = stream.next(budget);
          if (next.kind === 'over') cut = true;
          if (next.kind !== 'session') break;
          position += 1;
          if (position > question.offset) page.push({ passage: next.passage, body });
        }
        if (cut) break;
      }
      sessions = bodies[0][1].size + bodies[1][1].size;
      exact = true;
    } else {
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
      cut = last === 'over';
      // What is said of the page's hits comes before the counting, which takes what is left of the budget.
      const said = page.map(({ passage, body }) => search.more(passage, body, budget));
      if (!conversationDone) conversationDone = take(conversation, 'conversation', never) === 'exhausted';
      if (conversationDone && !activityDone) activityDone = take(activity ?? activityOnly(), 'activity', never) === 'exhausted';
      sessions = matched.size;
      exact = conversationDone && activityDone;
      return { kind: 'found', hits: page.map(({ passage, body }, at) => hitOf(index, redaction, passage, body, said[at] ?? null)), sessions, exact, cut, unchecked: search.unchecked(), unreadable: search.unreadable(), state };
    }
    return { kind: 'found', hits: page.map(({ passage, body }) => hitOf(index, redaction, passage, body, search.more(passage, body, budget))), sessions, exact, cut, unchecked: 0, unreadable: 0, state };
  } catch (error) {
    if (error instanceof SearchRefusal) return { kind: 'refused', reason: refusalOf(error) };
    if (error instanceof Unnarrowed) return { kind: 'refused', reason: 'an exact text must have at least three characters and at most 1,024, and no half of a character pair' };
    throw error;
  }
}

function hitOf(index: SessionIndex, redaction: Redaction, passage: Passage, body: Body, more: Hit['more']): Hit {
  const read = index.read(passage.key);
  return { session: shown(passage.file, redaction), body, place: passage.key, kind: read === null ? null : read.kind, excerpt: read === null ? null : passage.excerpt(read), more };
}

// ----------------------------------------------------------------------------------------------------------- list

/** Newest first by the last entry read, or by the start where no entry had a time; then by the file's id. */
const byLastEntryDescending = (a: SessionFile, b: SessionFile): number => {
  const [x, y] = [instant(a.lastEntry) ?? instant(a.started), instant(b.lastEntry) ?? instant(b.started)];
  return x === y ? a.id - b.id : x === null ? 1 : y === null ? -1 : y - x;
};

export function list(index: SessionIndex, redaction: Redaction, question: Extract<Question, { kind: 'list' }>): Listed {
  const files = sessionsOf(index, question.filter).sort(byLastEntryDescending);
  return { kind: 'listed', sessions: files.slice(question.offset, question.offset + question.limit).map((file) => shown(file, redaction)), total: files.length, state: stateOf(index, question.setting) };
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

/** The beginning of a text within a number of bytes of UTF-8, at a boundary of characters, and how many bytes were left out. */
function cut(text: string, bytes: number): { text: string; cutBytes: number } {
  const whole = Buffer.byteLength(text, 'utf8');
  if (whole <= bytes) return { text, cutBytes: 0 };
  let kept = 0;
  let units = 0;
  for (const character of text) {
    const size = Buffer.byteLength(character, 'utf8');
    if (kept + size > bytes) break;
    kept += size;
    units += character.length;
  }
  return { text: text.slice(0, units), cutBytes: whole - kept };
}

const cutOf = (kind: PartKind): number => kind === 'result' ? RESULT_BYTES : PART_BYTES;

function entryShown(file: SessionFile, line: Line, redaction: Redaction, asked: boolean): { entry: EntryShown; bytes: number } | null {
  const read = readEntry(line.bytes, redaction);
  if (read.parts.length === 0) return null;
  const parts: PartShown[] = read.parts.slice(0, PARTS_AN_ENTRY).map((part) => ({ kind: part.kind, ...cut(part.text, cutOf(part.kind)) }));
  return {
    entry: { place: [file.id, line.offset].join(SEPARATOR), timestamp: read.timestamp === undefined ? null : read.timestamp, parts, partsLeftOut: read.parts.length - parts.length, asked },
    bytes: parts.reduce((sum, part) => sum + Buffer.byteLength(part.text, 'utf8'), 0),
  };
}

const PLACE = /^(0|[1-9][0-9]*):(0|[1-9][0-9]*)(?::(0|[1-9][0-9]*))?$/;

/** The entries of a session around a place: those before it and those from it on, each way until the next would
 *  pass the bound. The first entry of each way is shown whatever its size, so reading on always moves. */
export function read(index: SessionIndex, redaction: Redaction, question: Extract<Question, { kind: 'read' }>): ReadOut | Refused {
  const state = stateOf(index, question.setting);
  let file: SessionFile | undefined;
  let offset = 0;
  let direction: Direction = question.direction;
  if (question.place !== null) {
    const match = PLACE.exec(question.place);
    if (match === null) return { kind: 'refused', reason: 'a place is what a hit of find gives, or what read gives to read on' };
    // A place names its file: one row of the catalogue is read, not all.
    const named = index.catalogue.file(Number(match[1]));
    file = named !== null && named.session === question.session ? named : undefined;
    offset = Number(match[2]);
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
    if (offset > size || (offset > 0 && byteAt(descriptor, offset - 1) !== LINE_FEED)) return { kind: 'refused', reason: 'no entry of the session begins at this place' };

    const before: EntryShown[] = [];
    let earlier: number | null = offset === 0 ? null : offset;
    if (direction !== 'after') {
      let bytes = 0;
      for (const line of linesBefore(descriptor, offset)) {
        const entry = entryShown(held, line, redaction, false);
        if (entry !== null) {
          if (before.length > 0 && bytes + entry.bytes > READ_BYTES_EACH_WAY) break;
          before.unshift(entry.entry);
          bytes += entry.bytes;
        }
        earlier = line.offset === 0 ? null : line.offset;
      }
    }
    const after: EntryShown[] = [];
    let later: number | null = offset;
    if (direction !== 'before') {
      let bytes = 0;
      later = null;
      for (const line of linesOf(descriptor, offset, size)) {
        const entry = entryShown(held, line, redaction, question.place !== null && line.offset === offset);
        if (entry !== null) {
          if (after.length > 0 && bytes + entry.bytes > READ_BYTES_EACH_WAY) { later = line.offset; break; }
          after.push(entry.entry);
          bytes += entry.bytes;
        }
      }
    } else if (offset >= size || lineFeedBefore(descriptor, size) < offset) later = null;
    const place = (at: number | null): string | null => at === null ? null : [held.id, at].join(SEPARATOR);
    return { kind: 'read', session: shown(held, redaction), entries: [...before, ...after], earlier: place(earlier), later: place(later), state };
  } finally {
    closeSync(descriptor);
  }
}

export function answer(index: SessionIndex, redaction: Redaction, question: Question, budget: Budget): Answer {
  switch (question.kind) {
    case 'find': return find(index, redaction, question, budget);
    case 'list': return list(index, redaction, question);
    case 'read': return read(index, redaction, question);
  }
}
