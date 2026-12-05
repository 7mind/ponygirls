#!/usr/bin/env node
/**
 * What one call of the context archive's find costs on a real session, against SQLite FTS5 indices over the same
 * text, and what an exact vector search costs at that session's size. Design note:
 * docs/drafts/20261205-1815-local-search-engine.md, section 3. Run with Node 24.22+:
 *   node index-probe.mjs SESSION.jsonl
 * Reads one session file and writes numbers only: no message text, no entry id, no path. No model, no network.
 * The index is built in a temporary directory, which is removed at the end. The vectors are random: the last
 * figures are the cost of the arithmetic, not a retrieval result.
 */
import { createReadStream, mkdtempSync, rmSync, statSync } from 'node:fs';
import { createHash } from 'node:crypto';
import { DatabaseSync } from 'node:sqlite';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';

const ARCHIVE_TYPE = 'ponygirls.context-archive';
const CHUNK_UNITS = 2048;
/** The context archive's bound on the targets of one batch. */
const BATCH_TARGETS = 64;
const file = process.argv[2];
if (file === undefined) throw new Error('usage: node index-probe.mjs SESSION.jsonl');
const now = () => performance.now();
const median = (xs) => [...xs].sort((a, b) => a - b)[Math.floor(xs.length / 2)];
const ms = (x) => `${x.toFixed(1)} ms`;
const sha256 = (text) => createHash('sha256').update(text, 'utf8').digest('hex');

/** Lines split at line feeds only: a JSON string may hold U+2028, which readline treats as a line end. */
async function* lines(path) {
  let rest = '';
  for await (const chunk of createReadStream(path, { encoding: 'utf8', highWaterMark: 1 << 24 })) {
    let from = 0;
    for (let at = chunk.indexOf('\n'); at >= 0; at = chunk.indexOf('\n', from)) {
      const line = rest + chunk.slice(from, at);
      rest = '';
      from = at + 1;
      if (line.length > 0) yield line;
    }
    rest += chunk.slice(from);
  }
  if (rest.length > 0) yield rest;
}

const t0 = now();
const records = new Map();
let entries = 0;
for await (const line of lines(file)) {
  entries++;
  if (!line.includes(`"${ARCHIVE_TYPE}"`)) continue;
  const entry = JSON.parse(line);
  if (entry.type === 'custom' && entry.customType === ARCHIVE_TYPE && entry.data && typeof entry.data.entryId === 'string') records.set(entry.data.entryId, entry.data);
}
const originals = new Map();
for await (const line of lines(file)) {
  const head = /"id":"([^"]+)"/.exec(line.slice(0, 600));
  if (head === null || !records.has(head[1]) || originals.has(head[1])) continue;
  const entry = JSON.parse(line);
  if (entry.type === 'message' && entry.id === head[1]) originals.set(entry.id, entry.message);
}
const readMs = now() - t0;

/** The text an archive's manifest selects, as findArchive reads it. */
function* selected(record, message) {
  if (record.selection.kind === 'result') {
    for (const part of message.content) if (part.type === 'text') yield part.text;
  } else {
    for (const { block, field } of record.selection.fields) {
      const part = message.content[block];
      if (part && part.type === 'toolCall' && typeof part.arguments[field] === 'string') yield part.arguments[field];
    }
  }
}

const archives = [];
let payloadChars = 0, textChars = 0, texts = 0, missing = 0;
for (const [id, record] of records) {
  const message = originals.get(id);
  if (message === undefined) { missing++; continue; }
  const payload = JSON.stringify(message);
  if (sha256(payload) !== record.sha256) throw new Error('an original does not have the digest of its manifest: this probe does not serialise as the extension does');
  payloadChars += payload.length;
  const parts = [...selected(record, message)];
  for (const text of parts) { textChars += text.length; texts++; }
  archives.push({ record, message, parts });
}
console.log(`session file: ${(statSync(file).size / 1e6).toFixed(0)} MB, ${entries} entries; read twice in ${(readMs / 1000).toFixed(1)} s`);
console.log(`archive manifests: ${records.size}; originals found: ${archives.length}, each with its manifest's digest; missing: ${missing}`);
console.log(`original message JSON: ${(payloadChars / 1e6).toFixed(1)} M chars; selected text: ${texts} strings, ${(textChars / 1e6).toFixed(1)} M chars; largest ${Math.max(0, ...archives.flatMap((a) => a.parts.map((p) => p.length)))} chars`);
if (archives.length <= BATCH_TARGETS) { console.log('too few archives for the probe'); process.exit(0); }

// Literals that occur: 12 characters cut from the middle of a text of a seeded choice; one that does not occur.
function pickLiteral(seed) {
  for (let k = 0; k < archives.length; k++) {
    const a = archives[(seed * 7919 + k * 104729) % archives.length];
    for (const p of a.parts) {
      const m = /[A-Za-z0-9_./-]{12}/.exec(p.slice(Math.floor(p.length / 2)));
      if (m !== null) return m[0];
    }
  }
  throw new Error('no literal found');
}
const present = [pickLiteral(1), pickLiteral(2), pickLiteral(3)];
const absent = 'zqxj-ABSENT-7f3k9q2w';
const occurrences = (text, query) => { let n = 0; for (let at = text.indexOf(query); at >= 0; at = text.indexOf(query, at + query.length)) n++; return n; };
/** What findArchive does with one archive before it searches it: serialise, hash, parse. */
function verified({ record, message }) {
  const payload = JSON.stringify(message);
  if (sha256(payload) !== record.sha256) throw new Error('digest changed');
  return JSON.parse(payload);
}
/** The work of findArchive for one call that reaches the end of the branch. */
function scan(query) {
  let hits = 0;
  for (const archive of archives) for (const text of selected(archive.record, verified(archive))) hits += occurrences(text, query);
  return hits;
}
const timed = (run, repeats) => { const ts = []; let value; for (let i = 0; i < repeats; i++) { const s = now(); value = run(); ts.push(now() - s); } return { value, ms: median(ts) }; };
const scanAbsent = timed(() => scan(absent), 5);
const scanPresent = present.map((q) => timed(() => scan(q), 3));
const onlyAbsent = timed(() => archives.reduce((n, a) => n + a.parts.reduce((m, text) => m + occurrences(text, absent), 0), 0), 5);
console.log(`\nfull scan as find does it (serialise, SHA-256, parse, indexOf), literal absent: ${ms(scanAbsent.ms)} (median of 5)`);
console.log(`the same, three literals that occur (${scanPresent.map((r) => r.value).join(', ')} occurrences): ${scanPresent.map((r) => ms(r.ms)).join(', ')}`);
console.log(`indexOf alone over the selected text, literal absent: ${ms(onlyAbsent.ms)}`);

// Indices. Contentless: the session file stays the only copy of the text.
const dir = mkdtempSync(join(tmpdir(), 'local-search-index-probe-'));
try {
  const db = new DatabaseSync(join(dir, 'index.sqlite'));
  db.exec('PRAGMA journal_mode=WAL; PRAGMA synchronous=NORMAL;');
  db.exec("CREATE VIRTUAL TABLE lit USING fts5(body, tokenize='trigram case_sensitive 1', detail='none', content='');");
  db.exec("CREATE VIRTUAL TABLE words USING fts5(body, tokenize='unicode61', content='');");
  db.exec('CREATE TABLE chunk(id INTEGER PRIMARY KEY, archive INTEGER NOT NULL, part INTEGER NOT NULL, start INTEGER NOT NULL, len INTEGER NOT NULL) STRICT;');
  const insertLit = db.prepare('INSERT INTO lit(rowid, body) VALUES(?, ?)');
  const insertWords = db.prepare('INSERT INTO words(rowid, body) VALUES(?, ?)');
  const insertChunk = db.prepare('INSERT INTO chunk(id, archive, part, start, len) VALUES(?, ?, ?, ?, ?)');
  const litRows = [];
  let chunks = 0;
  /** Indexes the archives of [from, to) in one transaction per index; the milliseconds each took. */
  function index(from, to) {
    let s = now();
    db.exec('BEGIN');
    for (let ai = from; ai < to; ai++) archives[ai].parts.forEach((text, pi) => { litRows.push([ai, pi]); insertLit.run(litRows.length, text); });
    db.exec('COMMIT');
    const lit = now() - s;
    s = now();
    db.exec('BEGIN');
    for (let ai = from; ai < to; ai++) archives[ai].parts.forEach((text, pi) => {
      for (let start = 0; start < text.length;) {
        let end = Math.min(text.length, start + CHUNK_UNITS);
        if (end < text.length) { const nl = text.lastIndexOf('\n', end); if (nl > start + CHUNK_UNITS / 2) end = nl + 1; }
        chunks++;
        insertChunk.run(chunks, ai, pi, start, end - start);
        insertWords.run(chunks, text.slice(start, end));
        start = end;
      }
    });
    db.exec('COMMIT');
    return { lit, words: now() - s };
  }
  const bulk = index(0, archives.length - BATCH_TARGETS);
  const batchChars = archives.slice(-BATCH_TARGETS).reduce((n, a) => n + a.parts.reduce((m, p) => m + p.length, 0), 0);
  const batch = index(archives.length - BATCH_TARGETS, archives.length);
  db.exec('PRAGMA wal_checkpoint(TRUNCATE)');
  const sizes = db.prepare("SELECT CASE WHEN name LIKE 'lit%' THEN 'literal (trigram) index' WHEN name LIKE 'words%' THEN 'word index' ELSE 'chunk table' END AS part, sum(pgsize) AS bytes FROM dbstat GROUP BY 1 ORDER BY 1").all();
  console.log(`\nindex build, all but the last ${BATCH_TARGETS} archives: literal (trigram, case-sensitive, no positions, contentless) ${(bulk.lit / 1000).toFixed(1)} s; word index (unicode61, positions, contentless) over chunks of at most ${CHUNK_UNITS} units ${(bulk.words / 1000).toFixed(1)} s`);
  console.log(`adding the last ${BATCH_TARGETS} archives (${(batchChars / 1e6).toFixed(2)} M chars) to the built indices: literal ${ms(batch.lit)}, words ${ms(batch.words)}`);
  console.log(`${litRows.length} strings, ${chunks} chunks`);
  for (const row of sizes) console.log(`  ${row.part}: ${(Number(row.bytes) / 1e6).toFixed(1)} MB (${(Number(row.bytes) / textChars * 100).toFixed(0)}% of the selected text's character count)`);

  // Literal search through the index: the strings that hold every trigram of the literal, then find's own work on
  // the archives of those strings only.
  const trigramQuery = (literal) => { const grams = new Set(); for (let i = 0; i + 3 <= literal.length; i++) grams.add(literal.slice(i, i + 3)); return [...grams].map((g) => `"${g.replaceAll('"', '""')}"`).join(' AND '); };
  const candidates = db.prepare('SELECT rowid FROM lit WHERE lit MATCH ? ORDER BY rowid');
  function indexed(query) {
    const wanted = new Set();
    for (const { rowid } of candidates.all(trigramQuery(query))) wanted.add(litRows[Number(rowid) - 1][0]);
    let hits = 0;
    for (const ai of wanted) for (const text of selected(archives[ai].record, verified(archives[ai]))) hits += occurrences(text, query);
    return { hits, archives: wanted.size };
  }
  const idxAbsent = timed(() => indexed(absent), 21);
  console.log(`\nfind through the trigram index (candidates, then serialise, SHA-256, parse, indexOf on those), literal absent: ${ms(idxAbsent.ms)} (${idxAbsent.value.archives} candidate archives)`);
  present.forEach((q, i) => {
    const r = timed(() => indexed(q), 21);
    console.log(`  literal ${i + 1}: ${ms(r.ms)}; ${r.value.archives} candidate archives; ${r.value.hits} occurrences (the full scan found ${scanPresent[i].value}: ${r.value.hits === scanPresent[i].value ? 'equal' : 'DIFFERENT'})`);
  });
  // Ranked word search: three words taken from a text that holds the first literal.
  const sample = archives.flatMap((a) => a.parts).find((p) => p.includes(present[0]));
  const terms = [...new Set((sample.match(/[A-Za-z]{5,12}/g) ?? []).map((w) => w.toLowerCase()))].slice(0, 3);
  if (terms.length === 3) {
    const ranked = db.prepare('SELECT rowid, bm25(words) AS score FROM words WHERE words MATCH ? ORDER BY score LIMIT 10');
    const all = timed(() => ranked.all(terms.map((t) => `"${t}"`).join(' AND ')).length, 21);
    const any = timed(() => ranked.all(terms.map((t) => `"${t}"`).join(' OR ')).length, 21);
    const counts = terms.map((t) => db.prepare('SELECT count(*) AS n FROM words WHERE words MATCH ?').get(`"${t}"`).n);
    console.log(`ranked word search (BM25, best 10 of ${chunks} chunks), three words occurring in ${counts.join(', ')} chunks: all three ${ms(all.ms)} (${all.value} rows), any of them ${ms(any.ms)} (${any.value} rows)`);
  }
  db.close();
  // Exact vector search at this corpus size: seeded random unit vectors, one pass in plain JavaScript.
  for (const [dims, kind] of [[768, 'f32'], [768, 'f16'], [128, 'f32'], [128, 'f16']]) {
    const n = chunks;
    const Store = kind === 'f16' ? Float16Array : Float32Array;
    const matrix = new Store(n * dims);
    let seed = 20261205;
    const rand = () => { seed = (seed * 1664525 + 1013904223) >>> 0; return seed / 2 ** 32 - 0.5; };
    for (let r = 0; r < n; r++) { let norm = 0; const o = r * dims; for (let d = 0; d < dims; d++) { const v = rand(); matrix[o + d] = v; norm += v * v; } norm = Math.sqrt(norm); for (let d = 0; d < dims; d++) matrix[o + d] /= norm; }
    const q = new Float32Array(dims); { let norm = 0; for (let d = 0; d < dims; d++) { q[d] = rand(); norm += q[d] * q[d]; } norm = Math.sqrt(norm); for (let d = 0; d < dims; d++) q[d] /= norm; }
    const top = () => { const best = []; for (let r = 0; r < n; r++) { let dot = 0; const o = r * dims; for (let d = 0; d < dims; d++) dot += matrix[o + d] * q[d]; if (best.length < 10 || dot > best[best.length - 1][0]) { best.push([dot, r]); best.sort((a, b) => b[0] - a[0]); if (best.length > 10) best.pop(); } } return best.length; };
    const r = timed(top, 7);
    console.log(`exact cosine, best 10 of ${n} vectors, ${dims} dimensions as ${kind} (${(matrix.byteLength / 1e6).toFixed(0)} MB): ${ms(r.ms)}`);
  }
} finally {
  rmSync(dir, { recursive: true, force: true });
}
