// Each adapter against the real tool of this repository: the real `historian_recall` and `context_recall` answer over
// a fixture journal and a fixture archive, the adapters read those answers, and each hit's read call, executed
// against the real tool, gives that hit's text. A change of either tool's answer breaks this suite.
import assert from 'node:assert/strict';
import test from 'node:test';
import { MAX_QUERY_UNITS } from '@ponygirls/pi-search';
import { JOURNAL_INTERPRETATION } from '../../ponygirls-historian/src/chronicle-model.ts';
import { HYBRID_BUDGET_MILLISECONDS } from '../../ponygirls-historian/src/journal-hybrid.ts';
import { RECALL_TOOL as HISTORIAN_RECALL, MAX_PAGE_ITEMS } from '../../ponygirls-historian/src/recall.ts';
import { ScriptedService, hybridToolOn, journalIn, manualClock, toolOn, watchedPorts, watchedSemantic } from '../../ponygirls-historian/tests/recall-fixtures.mjs';
import { MAX_FIND_ITEMS, MAX_FIND_QUERY_CHARS, RECALL_TOOL as ARCHIVE_RECALL } from '../../ponygirls-context-archive/src/archive.ts';
import { ARCHIVE, ARCHIVE_LONGEST_QUERY, ARCHIVE_PAGE_HITS, ARCHIVE_TOOL } from '../src/archive.ts';
import { HISTORIAN, HISTORIAN_FIRST_LINE, HISTORIAN_LONGEST_WORD_QUERY, HISTORIAN_TOOL } from '../src/historian.ts';
import { RECALL_FIRST_LINE } from '../src/answer.ts';
import { MAX_LIMIT } from '../src/tool.ts';
import { ARCHIVED_NOTES, archivableHistory, archive, archivedNote, journalOf, localSources, realSession, scratch } from './fixtures.mjs';

const collapsed = text => text.replace(/\s+/g, ' ').trim();
/** The journal of the fixture: two episodes, the first revised, so that its latest revision is the second. */
function writeJournal(t, agentDir, cwd) {
  const journal = journalOf(t, agentDir, cwd);
  const first = journal.begin('session-a', 'Gateway outage', ['SUPERSEDED the KESTREL gateway was thought to be down']);
  const gateway = journal.revise('session-a', first, 'Gateway restart', ['The KESTREL gateway was restarted at noon', 'The restart cleared the queue of pending jobs']);
  const rollout = journal.begin('session-b', 'KESTREL rollout', ['The rollout of build 1003 was stopped', 'A second KESTREL gateway took the load']);
  return { gateway, rollout };
}

test("the adapters name the sources' own tools and their own bounds", () => {
  assert.equal(HISTORIAN_TOOL, HISTORIAN_RECALL);
  assert.equal(HISTORIAN_FIRST_LINE, JOURNAL_INTERPRETATION);
  assert.ok(MAX_LIMIT <= MAX_PAGE_ITEMS, 'the Historian takes every limit recall takes');
  assert.equal(HISTORIAN_LONGEST_WORD_QUERY, MAX_QUERY_UNITS, "the bound of the engine's word query, which the Historian's words and hybrid modes pass on");
  assert.equal(ARCHIVE_TOOL, ARCHIVE_RECALL);
  assert.equal(ARCHIVE_LONGEST_QUERY, MAX_FIND_QUERY_CHARS);
  assert.equal(ARCHIVE_PAGE_HITS, MAX_FIND_ITEMS);
});

test('real tools in a real session: every mode both sources have answers through its adapter, and every hit reads back', { timeout: 60000 }, async t => {
  const f = await realSession(t, { history: archivableHistory, prepare: (agentDir, cwd) => writeJournal(t, agentDir, cwd) });
  await archive(f);
  const calls = [
    { id: 'own', name: 'recall', arguments: { query: 'kestrel gateway' } },
    { id: 'lexical', name: 'recall', arguments: { query: 'gateway restarted', mode: 'lexical', limit: 5 } },
    { id: 'literal', name: 'recall', arguments: { query: 'KESTREL', mode: 'literal', limit: 10 } },
    { id: 'title', name: 'recall', arguments: { query: 'rollout', mode: 'literal', sources: ['historian'] } },
  ];
  const [own, lexical, literal, title] = (await f.turn(calls.map(localSources))).map(message => { assert.equal(message.isError, false, message.content[0].text); return message.details; });
  const nested = id => f.seen.filter(call => call.parent === id).map(call => [call.tool, call.input]);

  // What each source was asked: its own mode where none was chosen, the chosen one under its own name otherwise.
  assert.deepEqual(nested('own'), [[HISTORIAN_TOOL, { action: 'find', mode: 'words', query: 'kestrel gateway', limit: 3 }], [ARCHIVE_TOOL, { action: 'find', mode: 'words', query: 'kestrel gateway', limit: 3 }]]);
  assert.deepEqual(nested('lexical').map(([, input]) => [input.mode, input.limit]), [['words', 5], ['words', 5]]);
  assert.deepEqual(nested('literal').map(([, input]) => [input.mode, input.limit]), [['literal', 10], ['literal', ARCHIVE_PAGE_HITS]], 'the archive is asked for a page it has');
  for (const answer of [own, lexical, literal]) assert.deepEqual([answer.groups.map(group => group.id), answer.silent], [['historian', 'archive'], []]);

  const [ownJournal, ownArchive] = own.groups;
  assert.deepEqual([ownJournal.mode, ownJournal.modeChosen, ownJournal.total, ownJournal.hits.length, ownJournal.searched], ['words', false, 2, 2, "this project's journal"]);
  assert.deepEqual(ownJournal.hits.map(hit => hit.what), [
    'episode "KESTREL rollout" (ongoing, revision 1): claim 2, observation (observed)',
    'episode "Gateway restart" (ongoing, revision 2): claim 1, observation (observed)',
  ], "the Historian's own order: the episode revised last first");
  assert.deepEqual(ownJournal.hits.map(hit => hit.excerpt), ['A second KESTREL gateway took the load', 'The KESTREL gateway was restarted at noon']);
  assert.deepEqual([ownArchive.mode, ownArchive.modeChosen, ownArchive.total, ownArchive.hits.length, ownArchive.partial], ['words', false, ARCHIVED_NOTES, 3, null]);
  assert.equal(ownArchive.searched, "the archived tool text of this session's branch");
  assert.ok(ownArchive.hits.every(hit => hit.what === `archived tool text of entry ${f.ids.output}` && /KESTREL-\d\d the gateway/.test(hit.excerpt)));

  const [literalJournal, literalArchive] = literal.groups;
  assert.deepEqual([literalJournal.mode, literalJournal.modeChosen, literalJournal.total, literalJournal.hits.length], ['literal', true, 3, 3], 'a title and two claims of the latest revisions hold the literal');
  assert.ok(!JSON.stringify(literal).includes('SUPERSEDED'), 'nothing of a revision that was replaced');
  assert.deepEqual([literalArchive.mode, literalArchive.hits.length, literalArchive.total], ['literal', ARCHIVE_PAGE_HITS, null], 'a literal find of the archive counts nothing: there are more');
  assert.deepEqual(literalArchive.hits.map(hit => hit.excerpt.match(/KESTREL-\d\d/)[0]), Array.from({ length: ARCHIVE_PAGE_HITS }, (_unused, index) => archivedNote(index).slice(0, 10)), "the archive's own order");
  assert.deepEqual(title.groups[0].hits.map(hit => hit.what), ['episode "KESTREL rollout" (ongoing, revision 1): its title', 'episode "KESTREL rollout" (ongoing, revision 1): claim 1, observation (observed)']);
  assert.equal(title.groups[0].hits[0].excerpt, null);

  // Every hit's read call, executed by the model against the real tool, gives the hit's text.
  const hits = [own, lexical, literal, title].flatMap(answer => answer.groups.flatMap(group => group.hits.map(hit => ({ source: group.id, hit }))));
  assert.ok(hits.length >= 20);
  const reads = await f.turn(hits.map(({ hit }, index) => ({ id: `read-${index}`, name: hit.read.tool, arguments: hit.read.args })));
  // The same read lines, each given to recall as `read`: after its two head lines the answer is the text that the
  // real tool gave to the model's own call, and the nested call is the read line's, with nothing added or left out.
  const through = await f.turn(hits.map(({ hit }, index) => ({ id: `through-${index}`, name: 'recall', arguments: { read: hit.read } })));
  hits.forEach(({ source, hit }, index) => {
    const what = `${source}: ${JSON.stringify(hit.read)}`;
    assert.equal(through[index].isError, false, `${what}: ${through[index].content[0].text}`);
    assert.equal(through[index].content[0].text, `${RECALL_FIRST_LINE}\nRead by ${source === 'archive' ? 'Context archive' : 'Historian'} (${source}) with ${hit.read.tool}:\n${reads[index].content[0].text}`, what);
    assert.deepEqual(nested(`through-${index}`), [[hit.read.tool, hit.read.args]], what);
  });
  // Among them the Historian's hit of a title, whose read line has no offset, and its claims, whose lines have one.
  assert.deepEqual([...new Set(hits.filter(({ source }) => source === 'historian').map(({ hit }) => Object.keys(hit.read.args).join(',')))].sort(), ['action,episodeId,revision', 'action,episodeId,revision,offset']);
  hits.forEach(({ source, hit }, index) => {
    const message = reads[index], text = message.content[0].text;
    assert.equal(message.isError, false, `${JSON.stringify(hit.read)}: ${text}`);
    if (source === 'archive') {
      const page = JSON.parse(text);
      assert.equal(page.entryId, f.ids.output);
      assert.ok(collapsed(page.payload).startsWith(hit.excerpt), `the read begins with the excerpt: ${hit.excerpt}`);
      return;
    }
    assert.ok(text.startsWith(`${HISTORIAN_FIRST_LINE}\n`));
    const page = JSON.parse(text.slice(HISTORIAN_FIRST_LINE.length + 1));
    assert.ok(hit.what.startsWith(`episode "${page.title}" (${page.status}, revision ${page.revision}): `), hit.what);
    if (hit.excerpt === null) return;
    const [heading, claim] = page.text.split('\n');
    assert.ok(hit.what.endsWith(`: claim ${heading.match(/^Claim (\d+) of \d+: /)[1]}, ${heading.split(': ')[1]}`), `${hit.what} is the claim the read begins with: ${heading}`);
    assert.ok(claim.includes(hit.excerpt), `the claim holds the excerpt: ${hit.excerpt}`);
  });
  // What the adapter takes for another form of answer is what the real read refuses: an offset below 0, a digest in another notation.
  const { entryId, sha256, offset } = ownArchive.hits[0].read.args;
  const refusedReads = await f.turn([
    { id: 'offset', name: ARCHIVE_TOOL, arguments: { action: 'read', entryId, sha256, offset: -1 } },
    { id: 'prefixed', name: ARCHIVE_TOOL, arguments: { action: 'read', entryId, sha256: `sha256:${sha256}`, offset } },
    { id: 'upper', name: ARCHIVE_TOOL, arguments: { action: 'read', entryId, sha256: sha256.toUpperCase(), offset } },
  ]);
  assert.deepEqual(refusedReads.map(message => message.isError), [true, true, true]);
  assert.match(sha256, /^[0-9a-f]{64}$/);
  assert.deepEqual(f.errors, []);
});

test('real tools in a real session: the bounds of the archive are kept, and what a source refuses is its own failure', { timeout: 60000 }, async t => {
  const f = await realSession(t, { history: archivableHistory, prepare: (agentDir, cwd) => writeJournal(t, agentDir, cwd) });
  await archive(f);
  const longest = 'k'.repeat(ARCHIVE_LONGEST_QUERY);
  const [fits, tooLong, hybrid, semantic, dated, all, punctuation] = (await f.turn([
    { id: 'fits', name: 'recall', arguments: { query: longest, mode: 'literal' } },
    { id: 'too-long', name: 'recall', arguments: { query: `${longest}k`, mode: 'literal' } },
    { id: 'hybrid', name: 'recall', arguments: { query: 'gateway', mode: 'hybrid' } },
    { id: 'semantic', name: 'recall', arguments: { query: 'gateway', mode: 'semantic' } },
    { id: 'dated', name: 'recall', arguments: { query: 'gateway', after: '2026-12-01' } },
    { id: 'all', name: 'recall', arguments: { query: 'gateway restarted', scope: 'all', limit: 1 } },
    { id: 'punctuation', name: 'recall', arguments: { query: '?!' } },
  ].map(localSources))).map(message => { assert.equal(message.isError, false, message.content[0].text); return message.details; });
  const silent = answer => answer.silent.map(source => [source.id, source.status, source.reason]);

  assert.deepEqual(silent(fits), [
    ['historian', 'empty', "mode literal, searched this project's journal"],
    ['archive', 'empty', "mode literal, searched the archived tool text of this session's branch"],
  ], 'a query of the longest length the archive takes is searched');
  assert.deepEqual(silent(tooLong)[1], ['archive', 'not-applicable', `its tool takes a query of at most ${ARCHIVE_LONGEST_QUERY} UTF-16 units; this one has ${ARCHIVE_LONGEST_QUERY + 1}`]);
  assert.equal(silent(tooLong)[0][1], 'empty', 'the Historian has no such bound and was searched');
  assert.deepEqual(silent(hybrid), [
    ['historian', 'failed', "find refused: mode hybrid needs an embedding service, and this host's settings configure none; words and literal answer"],
    ['archive', 'not-applicable', 'it cannot search in mode hybrid; it has lexical, literal'],
  ]);
  assert.deepEqual(silent(semantic), [
    ['historian', 'not-applicable', 'it cannot search in mode semantic; it has lexical, hybrid, literal'],
    ['archive', 'not-applicable', 'it cannot search in mode semantic; it has lexical, literal'],
  ]);
  assert.deepEqual(silent(dated), [
    ['historian', 'not-applicable', 'it cannot narrow a search by date (after, before)'],
    ['archive', 'not-applicable', 'it cannot narrow a search by date (after, before)'],
  ]);
  assert.deepEqual(f.seen.filter(call => ['too-long', 'semantic', 'dated'].includes(call.parent)).map(call => [call.parent, call.tool]), [['too-long', HISTORIAN_TOOL]], 'a source that cannot apply what was chosen is not called');
  assert.deepEqual(all.groups.map(group => [group.id, group.searched, group.hits.length, group.total]), [
    ['historian', "this project's journal only: the Historian reaches no other project", 1, 1],
    ['archive', "the archived tool text of this session's branch only: the archive reaches no other session", 1, ARCHIVED_NOTES],
  ]);
  // The engine refuses a word query without a letter or digit: an error of each source's own tool.
  assert.deepEqual(punctuation.silent.map(source => [source.id, source.status]), [['historian', 'failed'], ['archive', 'failed']]);
  assert.ok(punctuation.silent.every(source => source.reason.length > 0 && !source.reason.startsWith(HISTORIAN_FIRST_LINE)), JSON.stringify(punctuation.silent));
  assert.deepEqual(f.errors, []);
});

test("real tools in a real session: the Historian's bound on a query by words is kept in its words and hybrid modes, and a literal has none", { timeout: 60000 }, async t => {
  const f = await realSession(t, { history: archivableHistory, prepare: (agentDir, cwd) => writeJournal(t, agentDir, cwd) });
  await archive(f);
  // Queries of many short words, so that no word is too long: one of the longest length, and one unit longer.
  const fits = `${'a '.repeat(HISTORIAN_LONGEST_WORD_QUERY / 2 - 1)}aa`, tooLong = `${'a '.repeat(HISTORIAN_LONGEST_WORD_QUERY / 2)}a`;
  assert.deepEqual([fits.length, tooLong.length], [HISTORIAN_LONGEST_WORD_QUERY, HISTORIAN_LONGEST_WORD_QUERY + 1]);
  const results = await f.turn([
    { id: 'lexical-fits', name: 'recall', arguments: { query: fits, mode: 'lexical' } },
    { id: 'lexical-long', name: 'recall', arguments: { query: tooLong, mode: 'lexical' } },
    { id: 'own-fits', name: 'recall', arguments: { query: fits } },
    { id: 'own-long', name: 'recall', arguments: { query: tooLong } },
    { id: 'hybrid-long', name: 'recall', arguments: { query: tooLong, mode: 'hybrid' } },
    { id: 'literal-long', name: 'recall', arguments: { query: tooLong, mode: 'literal' } },
    // The bound is the real tool's own: asked directly, it refuses the longer query by words and takes it as a literal.
    { id: 'tool-fits', name: HISTORIAN_TOOL, arguments: { action: 'find', mode: 'words', query: fits } },
    { id: 'tool-long', name: HISTORIAN_TOOL, arguments: { action: 'find', mode: 'words', query: tooLong } },
    { id: 'tool-literal', name: HISTORIAN_TOOL, arguments: { action: 'find', mode: 'literal', query: tooLong } },
  ].map(localSources));
  const historian = id => { const message = results.find(each => each.toolCallId === id); assert.equal(message.isError, false); return message.details.silent.find(source => source.id === 'historian'); };
  const searched = mode => ({ id: 'historian', title: 'Historian', status: 'empty', reason: `mode ${mode}, searched this project's journal` });
  const refused = mode => ({ id: 'historian', title: 'Historian', status: 'not-applicable',
    reason: `in mode ${mode} its tool takes a query of at most ${HISTORIAN_LONGEST_WORD_QUERY} UTF-16 units; this one has ${HISTORIAN_LONGEST_WORD_QUERY + 1}` });
  assert.deepEqual(historian('lexical-fits'), searched('words'));
  assert.deepEqual(historian('lexical-long'), refused('words'));
  assert.deepEqual(historian('own-fits'), searched('words (its own: none was chosen)'));
  assert.deepEqual(historian('own-long'), refused('words'));
  assert.deepEqual(historian('hybrid-long'), refused('hybrid'));
  assert.deepEqual(historian('literal-long'), searched('literal'));
  assert.deepEqual(f.seen.filter(call => call.parent !== undefined).map(call => [call.parent, call.tool]),
    [['lexical-fits', HISTORIAN_TOOL], ['own-fits', HISTORIAN_TOOL], ['literal-long', HISTORIAN_TOOL]], 'every nested call: the archive takes none of these queries, and the Historian no longer one by words');
  assert.deepEqual(['tool-fits', 'tool-long', 'tool-literal'].map(id => results.find(each => each.toolCallId === id).isError), [false, true, false]);
  assert.match(results.find(each => each.toolCallId === 'tool-long').content[0].text, /query/);
  assert.deepEqual(f.errors, []);
});

test('the real historian_recall in the mode hybrid, with a scripted embedding service: the adapter reads its ranking and says while it is partial', async t => {
  const directory = scratch(t, 'hybrid');
  const journal = journalIn(t, directory, '/fixture/project');
  const { gateway } = (() => {
    const first = journal.begin('session-a', 'Gateway outage', ['SUPERSEDED the gateway was thought to be down']);
    return { gateway: journal.revise('session-a', first, 'Gateway restart', ['The HTTPServer was restarted at noon', 'The restart cleared the queue of pending jobs']) };
  })();
  journal.begin('session-b', 'Disk pressure', ['The disk of the build host filled up overnight', 'Old artifacts were deleted to free space']);
  const clock = manualClock();
  const service = new ScriptedService(clock);
  // The first request takes the whole budget of a call, so the first ranking is made before anything is embedded.
  service.takes = HYBRID_BUDGET_MILLISECONDS;
  const tool = hybridToolOn(t, journal, watchedPorts(clock).ports, watchedSemantic(service, clock));
  const query = { query: 'reboot web daemon', mode: HISTORIAN.abilities.modes.hybrid, scope: 'project', after: null, before: null, limit: 3 };
  const plan = HISTORIAN.plan(query);
  assert.deepEqual(plan.call, { tool: HISTORIAN_TOOL, args: { action: 'find', mode: 'hybrid', query: 'reboot web daemon', limit: 3 } });
  const readings = [];
  for (let calls = 0; calls < 50 && (readings.length === 0 || readings.at(-1).partial !== null); calls++) {
    const { text } = await tool.call(plan.call.args);
    readings.push(HISTORIAN.read({ text, isError: false }, query));
    service.takes = 0;
  }
  assert.ok(readings.every(reading => reading.kind === 'hits'), JSON.stringify(readings));
  assert.match(readings[0].partial, /^the ranking is partial: \d+ episodes were left out of it and \d+ passages took no part by meaning$/, 'the first call ranks before everything is embedded');
  const whole = readings.at(-1);
  assert.deepEqual([whole.partial, whole.hits.length, whole.total], [null, 3, null], 'a ranking with a next page counts nothing');
  assert.deepEqual(whole.hits[0], { what: 'episode "Gateway restart" (ongoing, revision 2): claim 1, observation (observed)', excerpt: 'The HTTPServer was restarted at noon',
    read: { tool: HISTORIAN_TOOL, args: { action: 'read', episodeId: tool.ids.short('episode', gateway.episodeId), revision: 2, offset: 0 } } });
  for (const hit of whole.hits.filter(each => each.excerpt !== null)) {
    const page = (await tool.call(hit.read.args)).details;
    assert.ok(page.text.split('\n')[1].includes(hit.excerpt), hit.excerpt);
  }
  // The bound of a query by words holds in the mode hybrid too: the real tool takes the longest and refuses one unit more.
  const longest = { ...query, query: `${'a '.repeat(HISTORIAN_LONGEST_WORD_QUERY / 2 - 1)}aa` }, longer = { ...query, query: `${longest.query}a` };
  const fitting = HISTORIAN.plan(longest);
  assert.equal(fitting.kind, 'call');
  assert.equal(HISTORIAN.read({ text: (await tool.call(fitting.call.args)).text, isError: false }, longest).kind, 'hits');
  assert.deepEqual(HISTORIAN.plan(longer), { kind: 'not-applicable',
    reason: `in mode hybrid its tool takes a query of at most ${HISTORIAN_LONGEST_WORD_QUERY} UTF-16 units; this one has ${HISTORIAN_LONGEST_WORD_QUERY + 1}` });
  await assert.rejects(tool.call({ action: 'find', mode: 'hybrid', query: longer.query }), /query/);
  // An answer in another mode than the one asked is not read as if it were the one asked.
  const words = await tool.call({ action: 'find', mode: 'words', query: 'restarted' });
  assert.deepEqual(HISTORIAN.read({ text: words.text, isError: false }, query), { kind: 'unreadable' });
});

test('an answer that an adapter does not know is unreadable, never guessed at; an error is the failure with its reason', async t => {
  const journal = journalIn(t, scratch(t, 'unreadable'), '/fixture/project');
  journal.begin('session-a', 'Gateway restart', ['The HTTPServer was restarted at noon']);
  const tool = toolOn(t, journal, watchedPorts(manualClock()).ports);
  const words = { query: 'restarted', mode: 'words', scope: 'project', after: null, before: null, limit: 3 };
  const { text } = await tool.call(HISTORIAN.plan(words).call.args);
  assert.equal(HISTORIAN.read({ text, isError: false }, words).kind, 'hits');
  const changed = [text.replace('"readOffset"', '"offset"'), text.replace('"total":1', '"total":"one"'), text.replace('"mode":"words"', '"mode":"literal"'),
    text.replace(HISTORIAN_FIRST_LINE, 'Another first line'), text.replace('"matched":"claim"', '"matched":"evidence"'), `${text}}`, ''];
  for (const each of changed) assert.deepEqual(HISTORIAN.read({ text: each, isError: false }, words), { kind: 'unreadable' }, each);
  // Coordinates that the tool's own read refuses are another form of answer, never a read call.
  const drifted = [text.replace('"readOffset":0', '"readOffset":-1'), text.replace('"readOffset":0', '"readOffset":1e300'), text.replace('"revision":1', '"revision":0'),
    text.replace(/"episodeId":"[^"]+"/, '"episodeId":""'), text.replace('"claim":1', '"claim":0'), text.replace('"nextOffset":null', '"nextOffset":-1')];
  for (const each of drifted) {
    assert.notEqual(each, text);
    assert.deepEqual(HISTORIAN.read({ text: each, isError: false }, words), { kind: 'unreadable' }, each);
  }
  for (const refusedByRead of [{ action: 'read', episodeId: journal.store.latest()[0].episodeId, revision: 0 }, { action: 'read', episodeId: journal.store.latest()[0].episodeId, offset: -1 }]) {
    await assert.rejects(tool.call(refusedByRead), undefined, `the real read refuses ${JSON.stringify(refusedByRead)}`);
  }
  assert.deepEqual(HISTORIAN.read({ text: `${HISTORIAN_FIRST_LINE}\nfind refused:\n  the reason`, isError: true }, words), { kind: 'failed', reason: 'find refused: the reason' });
  assert.deepEqual(HISTORIAN.read({ text: 'find mode must be one of: words, literal', isError: true }, words), { kind: 'failed', reason: 'find mode must be one of: words, literal' });

  const place = { entryId: 'e1', sha256: 'a'.repeat(64), excerpt: 'an excerpt', readOffset: 7, readLimit: 10 };
  const literal = { ...words, mode: 'literal' };
  const wordsAnswer = { warning: 'w', hits: [{ ...place, score: 1.5 }], total: 4, unindexed: 2, nextOffset: 1 }, literalAnswer = { warning: 'w', matches: [place], nextOffset: null };
  const read = { tool: ARCHIVE_TOOL, args: { action: 'read', entryId: 'e1', sha256: 'a'.repeat(64), offset: 7 } };
  assert.deepEqual(ARCHIVE.read({ text: JSON.stringify(wordsAnswer), isError: false }, words), { kind: 'hits', total: 4,
    partial: '2 archives of this branch are not indexed for words yet and were not searched; mode literal reaches them',
    hits: [{ what: 'archived tool text of entry e1', excerpt: 'an excerpt', read }] });
  assert.deepEqual(ARCHIVE.read({ text: JSON.stringify(literalAnswer), isError: false }, literal), { kind: 'hits', total: 1, partial: null,
    hits: [{ what: 'archived tool text of entry e1', excerpt: 'an excerpt', read }] });
  assert.equal(ARCHIVE.read({ text: JSON.stringify({ ...literalAnswer, nextOffset: 1 }), isError: false }, literal).total, null);
  const unknown = [[JSON.stringify(literalAnswer), words], [JSON.stringify(wordsAnswer), literal], [JSON.stringify({ ...wordsAnswer, hits: [{ ...place }] }), words],
    [JSON.stringify({ ...literalAnswer, matches: [{ ...place, sha256: 5 }] }), literal], ['[Context archived: stub]', words], ['', literal],
    // Coordinates and digests that the tool's own read refuses.
    [JSON.stringify({ ...literalAnswer, matches: [{ ...place, readOffset: -1 }] }), literal], [JSON.stringify({ ...wordsAnswer, hits: [{ ...place, score: 1, readOffset: -1 }] }), words],
    [JSON.stringify({ ...literalAnswer, matches: [{ ...place, sha256: `sha256:${place.sha256}` }] }), literal], [JSON.stringify({ ...literalAnswer, matches: [{ ...place, sha256: place.sha256.toUpperCase() }] }), literal],
    [JSON.stringify({ ...literalAnswer, matches: [{ ...place, sha256: place.sha256.slice(1) }] }), literal], [JSON.stringify({ ...literalAnswer, matches: [{ ...place, entryId: '' }] }), literal],
    [JSON.stringify({ ...literalAnswer, matches: [{ ...place, readOffset: 1e300 }] }), literal], [JSON.stringify({ ...literalAnswer, nextOffset: -1 }), literal]];
  for (const [each, query] of unknown) assert.deepEqual(ARCHIVE.read({ text: each, isError: false }, query), { kind: 'unreadable' }, each);
  assert.deepEqual(ARCHIVE.read({ text: 'Invalid context archive range (limit 1..8)', isError: true }, words), { kind: 'failed', reason: 'Invalid context archive range (limit 1..8)' });
});
