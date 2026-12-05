// The word rule on the examples of the word-search specification, section 2, and on the cases of Chronicle's
// WordRuleTest that the port keeps.
import assert from 'node:assert/strict';
import test from 'node:test';
import { fold, parts, runs, spaced, wordCharacter, words } from '../src/word-rule.ts';

const HIGHEST_CODE_POINT = 0x10ffff;
const CAPITAL_I_WITH_DOT_ABOVE = 0x0130;

test('a word character is a code point that is Alphabetic or a decimal digit', () => {
  const word = [0x61, 0x5a, 0x30, 0x39, 0x00e9, 0x0416, 0x03c2, 0x4e2d, 0x0660, 0x0966, 0x1d7ce, 0x093f, 0x24b6, 0x10400, 0x10428];
  const separator = [0x5f, 0x2d, 0x2e, 0x2f, 0x20, 0x0a, 0x0301, 0x0307, 0x00b2, 0x00bd, 0x2460, 0x1f600, 0x0000, 0xd800, 0xdc00];
  assert.deepEqual(word.filter((point) => !wordCharacter(point)), []);
  assert.deepEqual(separator.filter(wordCharacter), []);
});

test('the words are the longest runs of word characters of the fold', () => {
  const cases: [string, string[]][] = [
    ['deploy/team-services/gateway_deploy.py', ['deploy', 'team', 'services', 'gateway', 'deploy', 'py']],
    ['sha256', ['sha256']],
    ['k8s', ['k8s']],
    ['e907de146', ['e907de146']],
    ['v2', ['v2']],
    ['sha256 k8s e907de146 v2', ['sha256', 'k8s', 'e907de146', 'v2']],
    ['cafe\u0301s', ['cafe', 's']],
    ['ArchiveIndex', ['archiveindex']],
    ['  --Plain, TEXT!  ', ['plain', 'text']],
    ['x\u00b2y', ['x', 'y']],
    ['\u24b6', ['\u24d0']],
    ['', []],
    ['\u0130stanbul', ['i', 'stanbul']],
    ['ΟΔΟΣ ΤΗΣ', ['οδος', 'της']],
    ['a\u0000B', ['a', 'b']],
    ['a\ud800B', ['a', 'b']],
    ['a\udc00B\ud800', ['a', 'b']],
    ['\ud800', []],
  ];
  for (const [text, expected] of cases) assert.deepEqual(words(text), expected, JSON.stringify(text));
});

test('a space is put before a capital after a small letter or a digit, and before the last of several capitals that a small letter follows', () => {
  const cases: [string, string][] = [
    ['archiveIndex', 'archive Index'],
    ['sha256Sum', 'sha256 Sum'],
    ['HTTPServer', 'HTTP Server'],
    ['ArchiveIndex', 'Archive Index'],
    ['PostgresArchiveIndex.scala', 'Postgres Archive Index.scala'],
    ['UTF8String', 'UTF8 String'],
    ['K8S', 'K8 S'],
    ['aBCd', 'a B Cd'],
    ['ABc', 'A Bc'],
    ['AB', 'AB'],
    ['ABC', 'ABC'],
    ['AB1', 'AB1'],
    ['a B', 'a B'],
    ['archiveindex', 'archiveindex'],
    ['ARCHIVEINDEX', 'ARCHIVEINDEX'],
    ['sha256', 'sha256'],
    ['', ''],
    ['АрхивИндекс', 'Архив Индекс'],
    ['ΑρχείοΕυρετήριο', 'Αρχείο Ευρετήριο'],
    ['\u0660A\u0966B\ud835\udfceC', '\u0660 A\u0966 B\ud835\udfce C'],
    ['\ud801\udc28\ud801\udc00', '\ud801\udc28 \ud801\udc00'],
    ['\ud801\udc00\ud801\udc00\ud801\udc28', '\ud801\udc00 \ud801\udc00\ud801\udc28'],
    ['\u4e2dA a\u4e2d', '\u4e2dA a\u4e2d'],
    ['a\u0000B', 'a\u0000B'],
    ['a\ud800B', 'a\ud800B'],
    ['\ud801aB', '\ud801a B'],
  ];
  for (const [text, expected] of cases) assert.equal(spaced(text), expected, JSON.stringify(text));
});

test('a titlecase letter is neither a capital nor a small letter and cuts nowhere', () => {
  for (const text of ['a\u01c5', '\u01c5A', 'A\u01c5a', 'AA\u01c5', 'a\u01c5A\u01c5a', '\u01c5Ab']) assert.equal(spaced(text), text);
  assert.deepEqual(parts('a\u01c5A'), ['a\u01c6a']);
});

test('the parts are the words of the spaced text, and the words keep the compound', () => {
  const cases: [string, string[], string[]][] = [
    ['ArchiveIndex', ['archiveindex'], ['archive', 'index']],
    ['HTTPServer', ['httpserver'], ['http', 'server']],
    ['UTF8String', ['utf8string'], ['utf8', 'string']],
    ['K8S', ['k8s'], ['k8', 's']],
    ['archiveIndex', ['archiveindex'], ['archive', 'index']],
    ['sha256Sum', ['sha256sum'], ['sha256', 'sum']],
    ['archiveindex', ['archiveindex'], ['archiveindex']],
    ['ARCHIVEINDEX', ['archiveindex'], ['archiveindex']],
    ['sha256', ['sha256'], ['sha256']],
    ['chronicle.ArchiveIndex', ['chronicle', 'archiveindex'], ['chronicle', 'archive', 'index']],
    ['archive_index', ['archive', 'index'], ['archive', 'index']],
    ['toString', ['tostring'], ['to', 'string']],
    ['\u0130stanbul', ['i', 'stanbul'], ['i', 'stanbul']],
    ['αΣ', ['ας'], ['α', 'σ']],
  ];
  for (const [text, compound, cut] of cases) {
    assert.deepEqual(words(text), compound, text);
    assert.deepEqual(parts(text), cut, text);
  }
});

test('a run is folded on its own: a capital sigma that ends a run is final whatever follows the run', () => {
  assert.equal(fold('ΟΔΟΣ.Name'), 'οδοσ.name', 'the fold of the whole text reads past the full stop, as TextFold does');
  assert.deepEqual(words('ΟΔΟΣ.Name'), ['οδος', 'name']);
  assert.deepEqual(words('ΟΔΟΣ.Name'), [...words('ΟΔΟΣ'), ...words('Name')]);
  assert.deepEqual(words('Α.Σ'), ['α', 'σ']);
});

test('the words of a text are the words of its runs, whatever stands between them', () => {
  const text = 'HTTPServer.ΟΔΟΣ\u0301\u0130x_sha256Sum';
  assert.deepEqual(runs(text), ['HTTPServer', 'ΟΔΟΣ', '\u0130x', 'sha256Sum']);
  assert.deepEqual(words(text), runs(text).flatMap(words));
  assert.deepEqual(parts(text), runs(text).flatMap(parts));
});

test('the fold takes a word character out of a word only for U+0130, and leaves a word in every run', () => {
  const leaving: number[] = [];
  for (let point = 0; point <= HIGHEST_CODE_POINT; point++) {
    if (!wordCharacter(point)) continue;
    const folded = words(String.fromCodePoint(point));
    assert.ok(folded.length >= 1, `U+${point.toString(16)} folds to no word`);
    if (folded.join('') !== fold(String.fromCodePoint(point))) leaving.push(point);
  }
  assert.deepEqual(leaving, [CAPITAL_I_WITH_DOT_ABOVE]);
});
