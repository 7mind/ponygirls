// What the tests of the tool share: session files of several projects, main and subagents', made of a small
// vocabulary so that a plain scan can say which sessions a question must find; and that scan.
import { appendFileSync, mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { compareInstants, type Instant } from '../src/dates.ts';
import type { Filter } from '../src/question.ts';
import type { Redaction } from '../src/redaction.ts';
import type { Origin, Setting } from '../src/setting.ts';
import { activityWanted } from '../src/setting.ts';
import { Corpus, Random, WHOLE_FILE, assistant, compaction, countedParts, isConversation, text, thinking, toolCall, toolResult, user, write, type Entry } from './support.ts';

export const VOCABULARY = ['alpha', 'bravo', 'charlie', 'delta', 'echo', 'foxtrot', 'golf', 'hotel'];
/** Words that stand only in parts of one body: `zulu` in the activity of some sessions, `yankee` in the conversation of some. */
export const ACTIVITY_WORD = 'zulu';
export const CONVERSATION_WORD = 'yankee';
/** Holds every trigram of `alpha bravo` and not the text itself: the index names it a candidate of that literal. */
export const DECOY = 'alpha zz ha b a bravo';
const HOUR = 3600 * 1000;
const DAY = 24 * HOUR;
export const FIRST_START = Date.parse('2026-11-01T08:00:00.000Z');

export interface Fixture {
  readonly path: string;
  readonly origin: Origin;
  readonly session: string;
  readonly project: string;
  readonly governing: string | null;
  readonly started: number;
  /** The time of the file's last entry: later for some sessions that started earlier. */
  readonly lastEntry: number;
  readonly name: string | null;
}

/** Sixteen sessions in three projects: ten main ones, each started a day after the one before, and six of subagents. */
export function fixtures(corpus: Corpus, scratch: string, seed: number): Fixture[] {
  const random = new Random(seed);
  const projects = ['one', 'two', 'three'].map((name) => { const directory = join(scratch, `project-${name}`); mkdirSync(directory, { recursive: true }); return directory; });
  const words = (count: number, extra: readonly string[]): string => {
    const drawn = Array.from({ length: count }, () => VOCABULARY[random.below(VOCABULARY.length)]!);
    for (const word of extra) drawn.splice(random.below(drawn.length + 1), 0, word);
    return drawn.join(' ');
  };
  const made: Fixture[] = [];
  const entriesOf = (at: number): Entry[] => {
    const entries: Entry[] = [];
    const count = 4 + random.below(10);
    for (let entry = 1; entry <= count; entry++) {
      const kind = random.below(5);
      const activity = at % 3 === 0 && random.below(3) === 0 ? [ACTIVITY_WORD] : [];
      const conversation = at % 4 === 1 && random.below(3) === 0 ? [CONVERSATION_WORD] : [];
      if (kind === 0) entries.push(user(entry, words(2 + random.below(4), conversation)));
      else if (kind === 1) entries.push(assistant(entry, [thinking(words(3, activity)), text(words(2 + random.below(3), conversation)), toolCall('bash', { command: words(2, activity) })]));
      else if (kind === 2) entries.push(toolResult(entry, words(3 + random.below(6), activity)));
      else if (kind === 3) entries.push(compaction(entry, words(3, conversation)));
      else entries.push(assistant(entry, [toolCall('read', { path: words(1, activity) })]));
    }
    if (at === 5) entries.push(toolResult(90, DECOY));
    if (at === 7) entries.push(user(91, DECOY));
    return entries;
  };
  for (let at = 0; at < 16; at++) {
    const main = at < 10;
    const governing = main ? null : `session-${(at - 10) % 4}`;
    const project = main ? projects[at % projects.length]! : projects[((at - 10) % 4) % projects.length]!;
    const session = `session-${at}`;
    const started = FIRST_START + at * DAY;
    const lastEntry = FIRST_START + 30 * DAY + ((at * 7) % 16) * HOUR;
    const name = at === 2 ? 'a named session' : null;
    const path = main ? corpus.mainPath(`--p${at % projects.length}--`, session) : corpus.subagentPath(governing!, `agent-${at}`, session);
    write(path, [
      { type: 'session', version: 3, id: session, timestamp: new Date(started).toISOString(), cwd: project }, ...entriesOf(at),
      ...(name === null ? [] : [{ type: 'session_info', id: 'n', parentId: null, timestamp: new Date(started).toISOString(), name }]),
      { type: 'custom', id: 'last', parentId: null, timestamp: new Date(lastEntry).toISOString(), customType: 'fixture', data: {} },
    ]);
    made.push({ path, origin: main ? 'main' : 'subagent', session, project, governing, started, lastEntry, name });
  }
  return made;
}

/** What is appended, without the byte that ends a line, to the file that is being written: an entry the index
 *  must not hold yet. */
export const UNENDED_WORD = 'tailword';
export interface JointFixtures {
  readonly files: Fixture[];
  /** The bytes of the line that is not ended. */
  readonly unendedBytes: number;
}

/** The sixteen sessions and four more, each of a kind that a filter can get wrong: a subagent's session whose own
 *  working directory is of another project than the session that governs it; a session whose working directory
 *  is gone; a second file of a session id that another file has, in another project and of another day; and a
 *  file whose last line is not ended. */
export function jointFixtures(corpus: Corpus, scratch: string, seed: number): JointFixtures {
  const files = fixtures(corpus, scratch, seed);
  const project = (name: string): string => join(scratch, `project-${name}`);
  const entries = (mark: string): Entry[] => [
    user(1, `alpha bravo ${mark}`), assistant(2, [thinking(`${ACTIVITY_WORD} alpha ${mark}`), text(`golf hotel echo ${CONVERSATION_WORD}`), toolCall('bash', { command: `alpha bravo ${ACTIVITY_WORD}` })]),
    toolResult(3, `golf hotel ${ACTIVITY_WORD} alpha`), compaction(4, 'bravo alpha charlie'),
  ];
  const add = (fixture: Omit<Fixture, 'lastEntry' | 'name'>, cwd: string, mark: string): Fixture => {
    const lastEntry = fixture.started + HOUR / 2;
    write(fixture.path, [{ type: 'session', version: 3, id: fixture.session, timestamp: new Date(fixture.started).toISOString(), cwd }, ...entries(mark),
      { type: 'custom', id: 'last', parentId: null, timestamp: new Date(lastEntry).toISOString(), customType: 'fixture', data: {} }]);
    const made = { ...fixture, lastEntry, name: null };
    files.push(made);
    return made;
  };
  // Governed by session-0, which is of project one; its own working directory is of project three.
  add({ path: corpus.subagentPath('session-0', 'agent-elsewhere', 'sub-elsewhere'), origin: 'subagent', session: 'sub-elsewhere', project: project('one'), governing: 'session-0', started: FIRST_START + 3 * DAY + HOUR }, project('three'), 'delta');
  // The nearest directory that is still there is the project's.
  add({ path: corpus.mainPath('--gone--', 'removed-cwd'), origin: 'main', session: 'removed-cwd', project: project('two'), governing: null, started: FIRST_START + 6 * DAY + HOUR }, join(project('two'), 'gone', 'deeper'), 'echo');
  // session-3 is of project one and of the fourth day: this file of the same id is of project two and of the twenty-first.
  add({ path: corpus.mainPath('--twice--', 'session-3'), origin: 'main', session: 'session-3', project: project('two'), governing: null, started: FIRST_START + 20 * DAY }, project('two'), 'foxtrot');
  const unended = add({ path: corpus.mainPath('--written--', 'being-written'), origin: 'main', session: 'being-written', project: project('three'), governing: null, started: FIRST_START + 8 * DAY + HOUR }, project('three'), 'hotel');
  const tail = JSON.stringify(user(9, `alpha bravo ${UNENDED_WORD} ${CONVERSATION_WORD}`));
  appendFileSync(unended.path, tail);
  return { files, unendedBytes: Buffer.byteLength(tail) };
}

/** The filters alone and together: each of project, session, after and before with each other, over the files
 *  that a filter can get wrong. */
export function jointFilters(files: readonly Fixture[]): Array<{ name: string; filter: Filter; narrowed?: boolean }> {
  const projects = [...new Set(files.map((file) => file.project))].sort();
  const all: Filter = { project: null, session: null, after: null, before: null };
  const day = (n: number) => at(FIRST_START + n * DAY);
  const [first, second] = files.filter((file) => file.session === 'session-3').sort((a, b) => a.started - b.started).map((file) => file.project) as [string, string];
  return [
    { name: 'every project', filter: all },
    ...projects.map((project, at) => ({ name: `project ${at}`, filter: { ...all, project } })),
    { name: 'one session id, which two files have', filter: { ...all, session: 'session-3' } },
    ...projects.map((project, at) => ({ name: `that session id in project ${at}`, filter: { ...all, project, session: 'session-3' } })),
    { name: 'that session id from the fifth day', filter: { ...all, session: 'session-3', after: day(4) } },
    { name: 'that session id before the fifth day', filter: { ...all, session: 'session-3', before: day(4) } },
    { name: 'that session id in a span that holds neither file', filter: { ...all, session: 'session-3', after: day(4), before: day(20) } },
    { name: 'that session id in a span that holds both', filter: { ...all, session: 'session-3', after: day(3), before: day(21) } },
    { name: 'that session id, one project, one span', filter: { ...all, project: projects[1]!, session: 'session-3', after: day(20), before: day(21) } },
    { name: 'the subagent whose directory is of another project, in its governing project', filter: { ...all, project: projects[0]!, session: 'sub-elsewhere' } },
    { name: 'the same in the project of its directory', filter: { ...all, project: projects[1]!, session: 'sub-elsewhere' } },
    { name: 'the session whose directory is gone', filter: { ...all, session: 'removed-cwd', after: day(6), before: day(7) } },
    { name: 'the file that is being written', filter: { ...all, session: 'being-written' } },
    { name: 'a session that is none', filter: { ...all, session: 'no-such-session' } },
    { name: 'a project that is none', filter: { ...all, project: '/no/such/project' } },
    { name: 'from the fifth day', filter: { ...all, after: day(4) } },
    { name: 'before the fifth day', filter: { ...all, before: day(4) } },
    ...projects.map((project, at) => ({ name: `days three to nine of project ${at}`, filter: { ...all, project, after: day(2), before: day(9) } })),
    { name: 'a span that holds nothing', filter: { ...all, after: day(5), before: day(5) } },
    // One bound in one project, without and with a session: each bound leaves fewer files than the filter without it.
    ...projects.flatMap((project, at) => [
      { name: `project ${at} from the fifth day`, filter: { ...all, project, after: day(4) }, narrowed: true },
      { name: `project ${at} before the fifth day`, filter: { ...all, project, before: day(4) }, narrowed: true },
    ]),
    // session-3 is of one project and the fourth day (day(3)), and of another project and the twenty-first (day(20)).
    { name: 'that session id in its first project from the day after its start', filter: { ...all, project: first, session: 'session-3', after: day(4) }, narrowed: true },
    { name: 'that session id in its first project from its start', filter: { ...all, project: first, session: 'session-3', after: day(3) } },
    { name: 'that session id in its first project before its start', filter: { ...all, project: first, session: 'session-3', before: day(3) }, narrowed: true },
    { name: 'that session id in its first project before the day after', filter: { ...all, project: first, session: 'session-3', before: day(4) } },
    { name: 'that session id in its second project from the day after its start', filter: { ...all, project: second, session: 'session-3', after: day(21) }, narrowed: true },
    { name: 'that session id in its second project from its start', filter: { ...all, project: second, session: 'session-3', after: day(20) } },
    { name: 'that session id in its second project before its start', filter: { ...all, project: second, session: 'session-3', before: day(20) }, narrowed: true },
    { name: 'that session id in its second project before the day after', filter: { ...all, project: second, session: 'session-3', before: day(21) } },
    // A tenth of a millisecond after the start of session-4: the session started before it, and not after.
    { name: 'from a time finer than a millisecond', filter: { ...all, after: { ...day(4), beyond: '1' } } },
    { name: 'before a time finer than a millisecond', filter: { ...all, before: { ...day(4), beyond: '1' } } },
    { name: 'between two times finer than a millisecond', filter: { ...all, after: { ...day(3), beyond: '5' }, before: { ...day(4), beyond: '5' } } },
  ];
}

const wordsOf = (value: string): string[] => value.toLowerCase().split(/[^a-z0-9]+/).filter((word) => word !== '');

/** How far each body of a file is indexed, by the file's path: the scan reads the lines that end before it. */
export type Prefixes = ReadonlyMap<string, { readonly conversation: number; readonly activity: number }>;

/** Which session files a question must find, by reading the files as far as their lines are ended: those with a
 *  conversation part that holds what is asked, and those with none such and an indexed activity part that does.
 *  The files are told by their paths: a session id may be that of two. */
export function scanned(files: readonly Fixture[], redaction: Redaction, setting: Setting, mode: 'words' | 'literal', query: string, filter: Filter, prefixes: Prefixes | null = null): { conversation: string[]; activity: string[] } {
  const asked = wordsOf(query);
  const holds = (value: string): boolean => mode === 'literal' ? value.includes(query) : asked.every((word) => wordsOf(value).includes(word));
  const conversation: string[] = [];
  const activity: string[] = [];
  for (const file of files) {
    if (filter.project !== null && file.project !== filter.project) continue;
    if (filter.session !== null && file.session !== filter.session) continue;
    if (filter.after !== null && compareInstants(at(file.started), filter.after) < 0) continue;
    if (filter.before !== null && compareInstants(at(file.started), filter.before) >= 0) continue;
    const prefix = prefixes === null ? { conversation: WHOLE_FILE, activity: WHOLE_FILE } : prefixes.get(file.path) ?? { conversation: 0, activity: 0 };
    if (countedParts(file.path, redaction, prefix.conversation).some((part) => isConversation(part.kind) && holds(part.text))) conversation.push(file.path);
    else if (activityWanted(setting, file.origin) && countedParts(file.path, redaction, prefix.activity).some((part) => !isConversation(part.kind) && holds(part.text))) activity.push(file.path);
  }
  return { conversation: conversation.sort(), activity: activity.sort() };
}

/** A whole millisecond as the instant a bound names. */
export const at = (milliseconds: number): Instant => ({ milliseconds, beyond: '' });
/** The key of the part that a hit's place names: the place without where in the part the passage is. */
export const keyOfPlace = (place: string): string => place.split(':').slice(0, 3).join(':');
/** What a question of a test carries beside what it asks: no view (a first page), and no session that asks. */
export const FIRST_PAGE = { view: null, ownFile: null } as const;
