// The reader: which parts of a session file are found, of which kind and under which key; that a key reads its
// text back; and that nothing else of a file reaches an index.
import assert from 'node:assert/strict';
import { appendFileSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import test from 'node:test';
import { partDocuments } from '../src/engine.ts';
import { keyOf } from '../src/keys.ts';
import type { PartKind } from '../src/parts.ts';
import { Corpus, MARKER, NO_REDACTION, WHOLE_FILE, assistant, compaction, countedParts, header, holdingBench, lineOf, message, sha256, text, thinking, toolCall, toolResult, user, withScratch } from './support.ts';

const EVERYWHERE = { kind: 'all' } as const;
const PAGE = { limit: 10, offset: 0 };
const LONG_ENTRY_CHARACTERS = 300_000;
const SEPARATORS = '\u0085 next line, \u2028 line separator, \u2029 paragraph separator';
const entry = (type: string, at: number, more: Record<string, unknown>): Record<string, unknown> => ({ type, id: `e${at}`, parentId: null, timestamp: '2026-12-01T10:00:00.000Z', ...more });

/** Words that stand only where the index must not look. */
const FORBIDDEN = ['zzsection', 'zzdeclaration', 'zzsystem', 'zzsignature', 'zzimage', 'zzdetails', 'zzshell', 'zzoutput', 'zzcustomrole', 'zzcustomdata',
  'zzcustommessage', 'zzcustomblock', 'zzlabel', 'zzname', 'zzedit', 'zzcheckpoint', 'zzunfinished', 'zztoolname', 'zzmodel', 'zzusage'];

interface Expected { readonly line: number; readonly place: number; readonly kind: PartKind; readonly text: string }

test('the parts of a file with every entry type: kinds, keys and texts; a key reads its text back; nothing else is indexed', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    const path = corpus.mainPath('--project--', 'session-one');
    const long = `${MARKER} ${'long '.repeat(LONG_ENTRY_CHARACTERS / 5)}end`;
    const lines: string[] = [
      lineOf(header('session-one', scratch)),
      lineOf(message(1, { role: 'system', content: 'zzsystem', sections: { preamble: `${MARKER} zzsection` }, toolsAdded: [{ name: 'read', description: `${MARKER} zzdeclaration`, parameters: {} }] })),
      lineOf(user(2, `${MARKER} first prompt`)),
      lineOf(message(3, { role: 'user', content: [{ type: 'image', data: 'enp6aW1hZ2U=', mimeType: 'image/png' }, { type: 'text', text: `${MARKER} second prompt` }] })),
      lineOf(assistant(4, [
        { type: 'thinking', thinking: `${MARKER} a thought`, thinkingSignature: 'zzsignature' },
        { type: 'text', text: `${MARKER} an answer`, textSignature: 'zzsignature' },
        { type: 'toolCall', id: 'call-1', name: 'zztoolname', arguments: { command: `${MARKER} ls`, flags: ['-l'] }, thoughtSignature: 'zzsignature' },
        { type: 'thinking', thinking: '', thinkingSignature: 'zzsignature', redacted: true },
        { type: 'toolCall', id: 'call-2', name: 'zztoolname' },
      ])),
      lineOf(message(5, { role: 'toolResult', toolCallId: 'call-1', toolName: 'zztoolname', content: [{ type: 'text', text: `${MARKER} listing` }, { type: 'image', data: 'enp6aW1hZ2U=', mimeType: 'image/png' }], details: { note: `${MARKER} zzdetails` }, isError: false })),
      lineOf(message(6, { role: 'bashExecution', command: `${MARKER} zzshell`, output: `${MARKER} zzoutput`, exitCode: 0, cancelled: false, truncated: false })),
      lineOf(message(7, { role: 'custom', customType: 'x', content: `${MARKER} zzcustomrole`, display: true })),
      lineOf(entry('model_change', 8, { provider: 'zzmodel', modelId: 'zzmodel' })),
      lineOf(entry('thinking_level_change', 9, { thinkingLevel: 'high' })),
      lineOf(entry('usage', 10, { kind: 'zzusage', provider: 'p', model: 'm', usage: {} })),
      lineOf({ ...compaction(11, `${MARKER} what happened so far`), systemMessage: { role: 'system', content: `${MARKER} zzcheckpoint`, toolsAdded: [] } }),
      lineOf(entry('context_edit', 12, { targetId: 'e2', replacement: { content: `${MARKER} zzedit` } })),
      lineOf(entry('branch_summary', 13, { fromId: 'e4', summary: `${MARKER} the branch that was left` })),
      lineOf(entry('custom', 14, { customType: 'x', data: { note: `${MARKER} zzcustomdata` } })),
      lineOf(entry('custom_message', 15, { customType: 'x', content: `${MARKER} zzcustommessage`, display: true })),
      lineOf(entry('custom_message', 16, { customType: 'x', content: [{ type: 'text', text: `${MARKER} zzcustomblock` }], display: false })),
      lineOf(entry('label', 17, { targetId: 'e2', label: `${MARKER} zzlabel` })),
      lineOf(entry('session_info', 18, { name: `${MARKER} zzname` })),
      lineOf(toolResult(19, `${MARKER} ${SEPARATORS}`)),
      lineOf(toolResult(20, long)),
      'this line is no JSON\n',
      '42\n',
      '\n',
      lineOf(user(21, `${MARKER} after the lines that are no entries`)),
    ];
    const unfinished = JSON.stringify(user(22, `${MARKER} zzunfinished`));
    writeFileSync(path, lines.join('') + unfinished);
    assert.ok(readFileSync(path).includes(Buffer.from('\u2028', 'utf8')), 'the separators stand unescaped in the file');
    assert.ok(lines[20]!.length > LONG_ENTRY_CHARACTERS);
    const offsets: number[] = [];
    for (let at = 0, offset = 0; at < lines.length; offset += Buffer.byteLength(lines[at]!), at++) offsets.push(offset);

    const expected: Expected[] = [
      { line: 2, place: 0, kind: 'user', text: `${MARKER} first prompt` },
      { line: 3, place: 1, kind: 'user', text: `${MARKER} second prompt` },
      { line: 4, place: 0, kind: 'thinking', text: `${MARKER} a thought` },
      { line: 4, place: 1, kind: 'assistant', text: `${MARKER} an answer` },
      { line: 4, place: 2, kind: 'call', text: `{"command":"${MARKER} ls","flags":["-l"]}` },
      { line: 5, place: 0, kind: 'result', text: `${MARKER} listing` },
      { line: 11, place: 0, kind: 'summary', text: `${MARKER} what happened so far` },
      { line: 13, place: 0, kind: 'summary', text: `${MARKER} the branch that was left` },
      { line: 19, place: 0, kind: 'result', text: `${MARKER} ${SEPARATORS}` },
      { line: 20, place: 0, kind: 'result', text: long },
      { line: 24, place: 0, kind: 'user', text: `${MARKER} after the lines that are no entries` },
    ];

    const made = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    try {
      await made.pass('everything');
      const { catalogue, conversation, activity } = made.index;
      const file = catalogue.fileAt(path);
      assert.ok(file !== null);
      assert.equal(file.offset, offsets[24]! + Buffer.byteLength(lines[24]!), 'read up to the last line feed, not into the unfinished line');
      assert.equal(file.skippedLines, 3);
      assert.equal(file.name, `${MARKER} zzname`);
      assert.equal(file.session, 'session-one');

      const conversationKinds: PartKind[] = ['user', 'assistant', 'summary'];
      for (const part of expected) {
        const key = keyOf({ file: file.id, offset: offsets[part.line]!, place: part.place });
        const [holds, other] = conversationKinds.includes(part.kind) ? [conversation, activity] : [activity, conversation];
        assert.equal(holds.digestOf(key), sha256(part.text), `the ${part.kind} of line ${part.line} is a document of its index`);
        assert.equal(other.digestOf(key), null);
        assert.deepEqual(made.index.read(key), { kind: part.kind, text: part.text, file });
      }
      assert.equal(partDocuments(conversation), expected.filter((part) => conversationKinds.includes(part.kind)).length);
      assert.equal(partDocuments(activity), expected.filter((part) => !conversationKinds.includes(part.kind)).length);
      // The same by the count that does not use the reader.
      assert.deepEqual(countedParts(path, NO_REDACTION, WHOLE_FILE).map((part) => ({ line: offsets.indexOf(part.offset), place: part.place, kind: part.kind, text: part.text })), expected);

      for (const word of FORBIDDEN) {
        assert.equal(conversation.words(word, EVERYWHERE, PAGE).total, 0, `${word} is in no conversation document`);
        assert.equal(activity.words(word, EVERYWHERE, PAGE).total, 0, `${word} is in no activity document`);
      }
      // A chunk of the separators' text holds the words on both sides of each: the line was not cut there.
      assert.equal(activity.words('next paragraph separator', EVERYWHERE, PAGE).total, 1);

      // Keys that name nothing.
      assert.equal(made.index.read(keyOf({ file: file.id, offset: offsets[4]!, place: 3 })), null, 'an empty thought is no part');
      assert.equal(made.index.read(keyOf({ file: file.id, offset: offsets[4]!, place: 4 })), null, 'a call without arguments is no part');
      assert.equal(activity.words('null', EVERYWHERE, PAGE).total, 0, 'and no text that is not in the file is indexed for it');
      assert.equal(made.index.built(), true);
      assert.equal(made.index.read(keyOf({ file: file.id, offset: offsets[1]!, place: 0 })), null, 'a system message has no part');
      assert.equal(made.index.read(keyOf({ file: file.id, offset: offsets[2]! + 1, place: 0 })), null, 'no line begins there');
      assert.equal(made.index.read(keyOf({ file: file.id + 1, offset: offsets[2]!, place: 0 })), null);
      assert.equal(made.index.read(keyOf({ file: file.id, offset: file.offset, place: 0 })), null, 'the unfinished line was not read');
      assert.equal(made.index.read('not a key'), null);

      // The line feed that Pi adds when it loads such a file makes the last line an entry.
      appendFileSync(path, '\n');
      await made.pass('everything');
      const grown = catalogue.fileAt(path);
      assert.ok(grown !== null);
      assert.equal(grown.id, file.id, 'a line feed after an unfinished line is an append');
      assert.deepEqual(made.index.read(keyOf({ file: file.id, offset: file.offset, place: 0 })), { kind: 'user', text: `${MARKER} zzunfinished`, file: grown });

      // The file is gone: nothing reads back.
      rmSync(path);
      assert.equal(made.index.read(keyOf({ file: file.id, offset: offsets[2]!, place: 0 })), null);
    } finally {
      made.close();
    }
  });
});

test('a file that does not begin with a session header is not a session', async () => {
  await withScratch(async (scratch) => {
    const corpus = new Corpus(scratch);
    writeFileSync(corpus.mainPath('--project--', 'no-header'), lineOf(user(1, `${MARKER} a prompt without a session`)));
    writeFileSync(corpus.mainPath('--project--', 'unfinished-header'), JSON.stringify(header('unfinished-header', scratch)));
    writeFileSync(corpus.mainPath('--project--', 'after-noise'), `noise\n${lineOf(header('after-noise', scratch))}${lineOf(assistant(1, [text(`${MARKER} answer`), thinking(`${MARKER} thought`), toolCall('bash', { command: MARKER })]))}`);
    const made = holdingBench({ root: join(scratch, 'index'), agentDirectory: corpus.agentDirectory });
    try {
      const result = await made.pass('everything');
      assert.equal(result.files, 3);
      assert.deepEqual(made.index.catalogue.files().map((file) => [file.session, file.skippedLines]), [['after-noise', 1]]);
      assert.equal(partDocuments(made.index.conversation), 1);
      assert.equal(partDocuments(made.index.activity), 2);
    } finally {
      made.close();
    }
  });
});
