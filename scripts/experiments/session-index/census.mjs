#!/usr/bin/env node
/**
 * A census of the Pi session files of this host: how much text of which kind they hold, how it repeats, how many
 * chunks the search engine would make of it, and how it spreads over months and projects. Read-only, numbers only.
 *
 *   search=$(nix build --no-link --print-out-paths .#ponygirls-pi-search)
 *   nice -n 10 node census.mjs --search "$search" [--deadline-minutes 30] [--workers 7]
 *
 * It reads the two trees `~/.pi/agent/sessions` (main sessions: one directory a project) and
 * `~/.pi/agent/subagents/<root>/sessions` (subagent sessions) and nothing else under the agent directory. A file is
 * opened read-only, never through Pi's session manager, and split at the byte 0x0A only. It prints counts, sizes,
 * times, shares and the type names of entries and of extensions' custom entries: never a path, a name of a file or
 * a project, an id, or a word of content. It writes no file. One process with worker threads: at most 8 threads work.
 */
import { createHash } from 'node:crypto';
import { closeSync, openSync, readSync, readdirSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';
import { performance } from 'node:perf_hooks';
import { pathToFileURL } from 'node:url';
import { Worker, isMainThread, parentPort, workerData } from 'node:worker_threads';

const READ_BYTES = 1 << 25;
const LINE_FEED = 0x0a;
/** A part whose content hash begins with a byte below this is in the sample: one sixteenth of the hash space. */
const SAMPLE_FIRST_BYTE_BELOW = 16;
const SAMPLE_SHARE = SAMPLE_FIRST_BYTE_BELOW / 256;
const HASH_KEY_BYTES = 10;
const LARGE_PART_BYTES = 64 * 1024;
const HUGE_PART_BYTES = 1024 * 1024;
/** The sizes of parts are counted in classes of this many to a doubling: a percentile is exact to about 4 %. */
const SIZE_CLASSES_PER_DOUBLING = 16;
const CORPORA = ['main', 'subagent'];
/** The kinds of text that are prose: what a person or a model wrote to be read. */
const PROSE_KINDS = new Set(['user text', 'assistant text', 'summary (compaction, branch)']);
const NOT_TEXT = 'not text';

function sizeClass(bytes) {
  return bytes === 0 ? 0 : 1 + Math.floor(Math.log2(bytes) * SIZE_CLASSES_PER_DOUBLING);
}
const classUpperBound = (index) => index === 0 ? 0 : Math.floor(2 ** (index / SIZE_CLASSES_PER_DOUBLING));

// ---------------------------------------------------------------------------------------------------- the worker
if (!isMainThread) {
  const { chunksOf, MAX_CHUNK_BYTES } = await import(workerData.chunksModule);
  /** What this worker has seen of the content hashes in the sample: by hash, the size and the occurrences by corpus and kind. */
  const sampled = new Map();

  function statsOf(file, kind) {
    let stats = file.kinds.get(kind);
    if (stats === undefined) {
      stats = { parts: 0, bytes: 0, largest: 0, above64k: 0, above1m: 0, classes: new Map(), ceilingChunks: 0, sampleBytes: 0, sampleCeilingChunks: 0, sampleChunks: 0 };
      file.kinds.set(kind, stats);
    }
    return stats;
  }

  /** One part of text of a kind. */
  function part(file, kind, text) {
    if (typeof text !== 'string') { file.oddParts += 1; return; }
    const bytes = Buffer.byteLength(text, 'utf8');
    const stats = statsOf(file, kind);
    stats.parts += 1;
    stats.bytes += bytes;
    if (bytes > stats.largest) stats.largest = bytes;
    if (bytes > LARGE_PART_BYTES) stats.above64k += bytes;
    if (bytes > HUGE_PART_BYTES) stats.above1m += bytes;
    const sized = sizeClass(bytes);
    stats.classes.set(sized, (stats.classes.get(sized) ?? 0) + 1);
    const ceiling = Math.ceil(bytes / MAX_CHUNK_BYTES);
    stats.ceilingChunks += ceiling;
    file.textBytes += bytes;
    if (PROSE_KINDS.has(kind)) file.proseBytes += bytes;
    const month = file.month;
    const aged = file.months.get(month) ?? { text: 0, prose: 0 };
    aged.text += bytes;
    if (PROSE_KINDS.has(kind)) aged.prose += bytes;
    file.months.set(month, aged);
    if (bytes === 0) return;
    const hash = createHash('sha1').update(text, 'utf8').digest();
    if (hash[0] >= SAMPLE_FIRST_BYTE_BELOW) return;
    stats.sampleBytes += bytes;
    stats.sampleCeilingChunks += ceiling;
    stats.sampleChunks += chunksOf(text).length;
    const key = hash.toString('latin1', 0, HASH_KEY_BYTES);
    let seen = sampled.get(key);
    if (seen === undefined) { seen = { bytes, places: new Map() }; sampled.set(key, seen); }
    const place = `${file.corpus}\u0000${kind}`;
    seen.places.set(place, (seen.places.get(place) ?? 0) + 1);
  }
  /** Bytes that are no text: encoded data. */
  function encoded(file, what, value) {
    if (typeof value !== 'string') return;
    const stats = statsOf(file, `${NOT_TEXT}: ${what}`);
    stats.parts += 1;
    stats.bytes += value.length;
    if (value.length > stats.largest) stats.largest = value.length;
  }
  /** The parts of a content: a string, or a list of text, image, thinking and tool call parts. */
  function content(file, value, kinds) {
    if (typeof value === 'string') { part(file, kinds.text, value); return; }
    if (!Array.isArray(value)) { if (value !== undefined && value !== null) file.oddParts += 1; return; }
    for (const piece of value) {
      if (piece === null || typeof piece !== 'object') { file.oddParts += 1; continue; }
      if (piece.type === 'text') {
        part(file, kinds.text, piece.text);
        encoded(file, 'signature', piece.textSignature);
      } else if (piece.type === 'thinking') {
        part(file, kinds.thinking, piece.thinking);
        encoded(file, 'signature', piece.thinkingSignature);
        encoded(file, 'redacted thinking', piece.data);
      } else if (piece.type === 'redacted_thinking' || piece.type === 'redactedThinking') {
        encoded(file, 'redacted thinking', piece.data);
      } else if (piece.type === 'toolCall') {
        part(file, kinds.call, JSON.stringify(piece.arguments === undefined ? null : piece.arguments));
        encoded(file, 'signature', piece.thoughtSignature);
      } else if (piece.type === 'image') {
        encoded(file, 'image', piece.data);
      } else {
        file.oddParts += 1;
      }
    }
  }
  function entry(file, value, lineBytes) {
    const type = typeof value.type === 'string' ? value.type : '(no type)';
    if (type === 'session') {
      file.header = { id: typeof value.id === 'string' ? value.id : null, cwd: typeof value.cwd === 'string' ? value.cwd : null, version: value.version, parent: value.parentSession !== undefined };
      return;
    }
    file.entries += 1;
    file.month = typeof value.timestamp === 'string' && /^\d{4}-\d{2}/.test(value.timestamp) ? value.timestamp.slice(0, 7) : 'unknown';
    let label = type;
    if (type === 'message') {
      const message = value.message === null || typeof value.message !== 'object' ? {} : value.message;
      const role = typeof message.role === 'string' ? message.role : '(no role)';
      label = `message: ${role}`;
      if (role === 'user') content(file, message.content, { text: 'user text', thinking: 'user text', call: 'user text' });
      else if (role === 'assistant') content(file, message.content, { text: 'assistant text', thinking: 'assistant thinking', call: 'tool call arguments' });
      else if (role === 'toolResult') {
        content(file, message.content, { text: 'tool result text', thinking: 'tool result text', call: 'tool result text' });
        if (message.details !== undefined) {
          const details = statsOf(file, `${NOT_TEXT}: tool result details (JSON)`);
          details.parts += 1;
          details.bytes += Buffer.byteLength(JSON.stringify(message.details), 'utf8');
        }
      } else if (role === 'bashExecution') {
        part(file, 'user bash command and output', message.command);
        part(file, 'user bash command and output', message.output);
      } else if (role === 'system') {
        // A system message holds the sections of the system prompt and the declarations of the tools that were added.
        content(file, message.content, { text: 'system message text', thinking: 'system message text', call: 'system message text' });
        if (message.sections !== null && typeof message.sections === 'object') for (const section of Object.values(message.sections)) part(file, 'system prompt section', typeof section === 'string' ? section : JSON.stringify(section));
        if (Array.isArray(message.toolsAdded)) for (const tool of message.toolsAdded) part(file, 'tool declaration (JSON)', JSON.stringify(tool));
      }
      else if (role === 'custom') content(file, message.content, { text: `custom message: ${String(message.customType)}`, thinking: 'custom message', call: 'custom message' });
      else part(file, `message of role ${role} (JSON)`, JSON.stringify(message));
    } else if (type === 'compaction' || type === 'branch_summary') {
      part(file, 'summary (compaction, branch)', value.summary);
    } else if (type === 'custom') {
      label = `custom: ${String(value.customType)}`;
      if (value.data !== undefined) part(file, `custom entry (JSON): ${String(value.customType)}`, JSON.stringify(value.data));
    } else if (type === 'custom_message') {
      label = `custom_message: ${String(value.customType)}`;
      const kind = `custom message: ${String(value.customType)}`;
      content(file, value.content, { text: kind, thinking: kind, call: kind });
    } else if (type === 'context_edit') {
      const kind = 'context edit replacement';
      if (value.replacement !== null && typeof value.replacement === 'object') content(file, value.replacement.content, { text: kind, thinking: kind, call: kind });
    } else if (type === 'label') {
      if (typeof value.label === 'string') part(file, 'label or session name', value.label);
    } else if (type === 'session_info') {
      if (typeof value.name === 'string') part(file, 'label or session name', value.name);
    }
    const typed = file.types.get(label) ?? { entries: 0, bytes: 0 };
    typed.entries += 1;
    typed.bytes += lineBytes;
    file.types.set(label, typed);
  }

  function line(file, bytes) {
    if (bytes.length === 0) return;
    let value;
    try { value = JSON.parse(bytes.toString('utf8')); } catch { value = undefined; }
    if (value === null || typeof value !== 'object' || Array.isArray(value)) { file.unparsable += 1; file.unparsableBytes += bytes.length; return; }
    entry(file, value, bytes.length);
  }

  /** Reads one file, splitting it at the byte 0x0A only. */
  function census(task) {
    const file = { ...task, path: undefined, bytes: 0, entries: 0, unparsable: 0, unparsableBytes: 0, oddParts: 0, textBytes: 0, proseBytes: 0, header: null, month: 'unknown',
      kinds: new Map(), types: new Map(), months: new Map() };
    const started = performance.now();
    const descriptor = openSync(task.path, 'r');
    try {
      const buffer = Buffer.allocUnsafe(READ_BYTES);
      let pending = [];
      for (;;) {
        const read = readSync(descriptor, buffer, 0, buffer.length, null);
        if (read === 0) break;
        file.bytes += read;
        let from = 0;
        for (let at = buffer.indexOf(LINE_FEED, from); at >= 0 && at < read; at = buffer.indexOf(LINE_FEED, from)) {
          if (pending.length > 0) { pending.push(Buffer.from(buffer.subarray(from, at))); line(file, Buffer.concat(pending)); pending = []; }
          else line(file, buffer.subarray(from, at));
          from = at + 1;
        }
        if (from < read) pending.push(Buffer.from(buffer.subarray(from, read)));
      }
      if (pending.length > 0) line(file, Buffer.concat(pending));
    } finally {
      closeSync(descriptor);
    }
    file.milliseconds = performance.now() - started;
    return file;
  }

  parentPort.on('message', (message) => {
    if (message.kind === 'file') {
      let result;
      try { result = census(message.task); } catch { result = { ...message.task, path: undefined, failed: true }; }
      parentPort.postMessage({ kind: 'file', result });
    } else if (message.kind === 'finish') {
      parentPort.postMessage({ kind: 'sample', sampled });
    }
  });
}

// ------------------------------------------------------------------------------------------------------ the main
if (isMainThread) {
  const options = { search: null, deadlineMinutes: 30, workers: 7, smallest: null };
  for (let at = 2; at < process.argv.length; at++) {
    if (process.argv[at] === '--search') options.search = process.argv[++at];
    else if (process.argv[at] === '--deadline-minutes') options.deadlineMinutes = Number(process.argv[++at]);
    else if (process.argv[at] === '--workers') options.workers = Number(process.argv[++at]);
    // To try the script: only the smallest files of each tree.
    else if (process.argv[at] === '--smallest') options.smallest = Number(process.argv[++at]);
    else throw new Error('usage: node census.mjs --search PI_SEARCH_PACKAGE [--deadline-minutes N] [--workers N]');
  }
  if (options.search === null || !(options.workers >= 1 && options.workers <= 7)) throw new Error('usage: node census.mjs --search PI_SEARCH_PACKAGE [--deadline-minutes N] [--workers 1..7]');
  const began = performance.now();
  const agent = join(homedir(), '.pi', 'agent');
  const SESSION_SUFFIX = '.jsonl';
  const directories = (path) => readdirSync(path, { withFileTypes: true }).filter((item) => item.isDirectory()).map((item) => item.name);
  const sessionFiles = (path) => readdirSync(path, { withFileTypes: true }).filter((item) => item.isFile() && item.name.endsWith(SESSION_SUFFIX)).map((item) => item.name);

  /** The files of both trees. A group is a project directory of the main sessions, or a root of subagent sessions. */
  const tasks = [];
  const groupNames = { main: [], subagent: [] };
  for (const project of directories(join(agent, 'sessions'))) {
    const group = groupNames.main.push(project) - 1;
    for (const name of sessionFiles(join(agent, 'sessions', project))) tasks.push({ corpus: 'main', group, agentDirectory: null, name, path: join(agent, 'sessions', project, name) });
  }
  for (const root of directories(join(agent, 'subagents'))) {
    const sessions = join(agent, 'subagents', root, 'sessions');
    let agents;
    try { agents = directories(sessions); } catch { continue; }
    const group = groupNames.subagent.push(root) - 1;
    for (const agentDirectory of agents) for (const name of sessionFiles(join(sessions, agentDirectory))) tasks.push({ corpus: 'subagent', group, agentDirectory, name, path: join(sessions, agentDirectory, name) });
  }
  for (const task of tasks) task.size = statSync(task.path).size;
  // The largest first, so that no worker is left alone with the largest file at the end.
  tasks.sort((a, b) => b.size - a.size);
  if (options.smallest !== null) for (const corpus of CORPORA) { const of = tasks.filter((task) => task.corpus === corpus); for (const task of of.slice(0, Math.max(0, of.length - options.smallest))) tasks.splice(tasks.indexOf(task), 1); }
  console.log(`session files found: main ${tasks.filter((task) => task.corpus === 'main').length} in ${groupNames.main.length} project directories; subagent ${tasks.filter((task) => task.corpus === 'subagent').length} in ${groupNames.subagent.length} roots`);

  const chunksModule = pathToFileURL(join(options.search, 'dist', 'chunks.js')).href;
  const results = [];
  const samples = [];
  let next = 0, failed = 0, deadlineReached = false;
  const deadline = began + options.deadlineMinutes * 60_000;
  await new Promise((resolve) => {
    let working = options.workers;
    for (let number = 0; number < options.workers; number++) {
      const worker = new Worker(new URL(import.meta.url), { workerData: { chunksModule } });
      const give = () => {
        if (performance.now() > deadline) deadlineReached = true;
        if (next < tasks.length && !deadlineReached) worker.postMessage({ kind: 'file', task: tasks[next++] });
        else worker.postMessage({ kind: 'finish' });
      };
      worker.on('message', (message) => {
        if (message.kind === 'file') {
          if (message.result.failed === true) failed += 1; else results.push(message.result);
          give();
        } else {
          samples.push(message.sampled);
          void worker.terminate();
          if (--working === 0) resolve();
        }
      });
      give();
    }
  });
  const readMilliseconds = performance.now() - began;

  // ------------------------------------------------------------------------------------------------ the tables
  const megabytes = (bytes) => (bytes / 1e6).toFixed(1);
  const share = (part, whole) => whole === 0 ? '-' : `${(100 * part / whole).toFixed(1)} %`;
  const pad = (value, width) => String(value).padStart(width);
  const sum = (values) => values.reduce((total, value) => total + value, 0);
  const quantile = (values, q) => { const ordered = [...values].sort((a, b) => a - b); return ordered.length === 0 ? 0 : ordered[Math.min(ordered.length - 1, Math.floor(q * ordered.length))]; };
  const views = [['main sessions', ['main']], ['subagent sessions', ['subagent']], ['both together', CORPORA]];
  const of = (corpora) => results.filter((result) => corpora.includes(result.corpus));

  console.log(`\nread: ${results.length} files of ${tasks.length}${deadlineReached ? ' (the deadline ended the run)' : ''}, ${failed} could not be read; ${megabytes(sum(results.map((r) => r.bytes)))} MB in ${(readMilliseconds / 1000).toFixed(1)} s with ${options.workers} workers: ${(sum(results.map((r) => r.bytes)) / 1e6 / (readMilliseconds / 1000)).toFixed(0)} MB/s together, ${(sum(results.map((r) => r.bytes)) / 1e6 / (sum(results.map((r) => r.milliseconds)) / 1000)).toFixed(0)} MB/s a worker (read, split, parse, measure, hash)`);

  for (const [title, corpora] of views) {
    const files = of(corpora);
    console.log(`\n== ${title} ==`);
    console.log(`1. files ${files.length}; bytes ${megabytes(sum(files.map((f) => f.bytes)))} MB; entries ${sum(files.map((f) => f.entries))}; lines that are no JSON object ${sum(files.map((f) => f.unparsable))} (${megabytes(sum(files.map((f) => f.unparsableBytes)))} MB); parts of an unknown shape ${sum(files.map((f) => f.oddParts))}; files without a header ${files.filter((f) => f.header === null).length}`);
    const versions = new Map();
    for (const file of files) { const version = file.header === null ? 'none' : String(file.header.version); versions.set(version, (versions.get(version) ?? 0) + 1); }
    console.log(`   format versions (files): ${[...versions].sort().map(([version, n]) => `${version}: ${n}`).join(', ')}`);
    const types = new Map();
    for (const file of files) for (const [label, typed] of file.types) { const total = types.get(label) ?? { entries: 0, bytes: 0 }; total.entries += typed.entries; total.bytes += typed.bytes; types.set(label, total); }
    console.log('   entries by type (for messages by role; for custom entries by the extension\'s type name), with the bytes of their lines:');
    for (const [label, typed] of [...types].sort((a, b) => b[1].bytes - a[1].bytes)) console.log(`     ${label.padEnd(58)} ${pad(typed.entries, 10)} entries ${pad(megabytes(typed.bytes), 10)} MB`);
  }

  /** The statistics of each kind, added over the files of some corpora. */
  function kindsOf(corpora) {
    const kinds = new Map();
    for (const file of of(corpora)) for (const [kind, stats] of file.kinds) {
      let total = kinds.get(kind);
      if (total === undefined) { total = { parts: 0, bytes: 0, largest: 0, above64k: 0, above1m: 0, classes: new Map(), ceilingChunks: 0, sampleBytes: 0, sampleCeilingChunks: 0, sampleChunks: 0 }; kinds.set(kind, total); }
      for (const name of ['parts', 'bytes', 'above64k', 'above1m', 'ceilingChunks', 'sampleBytes', 'sampleCeilingChunks', 'sampleChunks']) total[name] += stats[name];
      total.largest = Math.max(total.largest, stats.largest);
      for (const [sized, n] of stats.classes) total.classes.set(sized, (total.classes.get(sized) ?? 0) + n);
    }
    return kinds;
  }
  function percentile(stats, q) {
    let seen = 0;
    for (const [sized, n] of [...stats.classes].sort((a, b) => a[0] - b[0])) { seen += n; if (seen >= q * stats.parts) return Math.min(stats.largest, classUpperBound(sized)); }
    return stats.largest;
  }
  /** The chunks of a kind: the count from the parts' sizes, corrected by what the engine's rule gave on the sample. */
  const chunksOfKind = (stats) => Math.round(stats.ceilingChunks * (stats.sampleCeilingChunks === 0 ? 1 : stats.sampleChunks / stats.sampleCeilingChunks));

  // Repetition: the occurrences of each sampled content hash over the whole corpus, both kinds of session together.
  const occurrences = new Map();
  for (const sample of samples) for (const [key, seen] of sample) {
    let all = occurrences.get(key);
    if (all === undefined) { all = { bytes: seen.bytes, count: 0, places: new Map() }; occurrences.set(key, all); }
    for (const [place, n] of seen.places) { all.count += n; all.places.set(place, (all.places.get(place) ?? 0) + n); }
  }
  /** By corpus and kind: the sampled bytes, those in parts whose content occurs more than once, and those beyond the first occurrence. */
  const repeated = new Map();
  for (const all of occurrences.values()) for (const [place, n] of all.places) {
    const total = repeated.get(place) ?? { bytes: 0, inRepeated: 0, beyondFirst: 0 };
    total.bytes += n * all.bytes;
    if (all.count > 1) { total.inRepeated += n * all.bytes; total.beyondFirst += n * all.bytes * (all.count - 1) / all.count; }
    repeated.set(place, total);
  }
  const repetitionOf = (corpora, kinds) => {
    const total = { bytes: 0, inRepeated: 0, beyondFirst: 0 };
    for (const corpus of corpora) for (const kind of kinds) { const one = repeated.get(`${corpus}\u0000${kind}`); if (one !== undefined) for (const name of Object.keys(total)) total[name] += one[name]; }
    return total;
  };

  const totals = new Map();
  for (const [title, corpora] of views) {
    const kinds = kindsOf(corpora);
    const text = [...kinds].filter(([kind]) => !kind.startsWith(NOT_TEXT)).sort((a, b) => b[1].bytes - a[1].bytes);
    const textBytes = sum(text.map(([, stats]) => stats.bytes));
    console.log(`\n== ${title}: text by kind of part ==`);
    console.log(`2-5. ${'kind'.padEnd(52)} ${pad('parts', 10)} ${pad('MB', 9)} ${pad('share', 7)} | ${pad('median', 7)} ${pad('p90', 8)} ${pad('p99', 9)} ${pad('largest', 10)} | ${pad('>64 KB', 7)} ${pad('>1 MB', 7)} | ${pad('repeated', 8)} ${pad('removable', 9)} | ${pad('chunks', 10)}`);
    const row = (kind, stats, names) => {
      const repetition = repetitionOf(corpora, names);
      console.log(`     ${kind.padEnd(52)} ${pad(stats.parts, 10)} ${pad(megabytes(stats.bytes), 9)} ${pad(share(stats.bytes, textBytes), 7)} | ${pad(stats.median, 7)} ${pad(stats.p90, 8)} ${pad(stats.p99, 9)} ${pad(stats.largest, 10)} | ${pad(share(stats.above64k, stats.bytes), 7)} ${pad(share(stats.above1m, stats.bytes), 7)} | ${pad(share(repetition.inRepeated, repetition.bytes), 8)} ${pad(share(repetition.beyondFirst, repetition.bytes), 9)} | ${pad(stats.chunks, 10)}`);
    };
    for (const [kind, stats] of text) row(kind, { ...stats, median: percentile(stats, 0.5), p90: percentile(stats, 0.9), p99: percentile(stats, 0.99), chunks: chunksOfKind(stats) }, [kind]);
    const gathered = (title2, chosen) => {
      const stats = { parts: sum(chosen.map(([, s]) => s.parts)), bytes: sum(chosen.map(([, s]) => s.bytes)), largest: Math.max(0, ...chosen.map(([, s]) => s.largest)), above64k: sum(chosen.map(([, s]) => s.above64k)),
        above1m: sum(chosen.map(([, s]) => s.above1m)), chunks: sum(chosen.map(([, s]) => chunksOfKind(s))), median: '', p90: '', p99: '' };
      row(title2, stats, chosen.map(([kind]) => kind));
      return stats;
    };
    const prose = gathered('PROSE (user text, assistant text, summaries)', text.filter(([kind]) => PROSE_KINDS.has(kind)));
    const all = gathered('ALL TEXT', text);
    totals.set(title, { prose, all });
    const sampleBytes = sum(text.map(([, stats]) => stats.sampleBytes));
    console.log(`   repetition and the chunk correction come from the parts whose SHA-1 begins with a byte below ${SAMPLE_FIRST_BYTE_BELOW}: ${share(sampleBytes, textBytes)} of these bytes (${(100 * SAMPLE_SHARE).toFixed(2)} % of the hash space)`);
    console.log('   apart, what is no text:');
    for (const [kind, stats] of [...kinds].filter(([kind]) => kind.startsWith(NOT_TEXT)).sort((a, b) => b[1].bytes - a[1].bytes)) console.log(`     ${kind.padEnd(52)} ${pad(stats.parts, 10)} ${pad(megabytes(stats.bytes), 9)} MB${stats.largest > 0 ? `, largest ${stats.largest} bytes` : ''}`);
    const fileBytes = sum(of(corpora).map((f) => f.bytes));
    const notText = sum([...kinds].filter(([kind]) => kind.startsWith(NOT_TEXT)).map(([, stats]) => stats.bytes));
    console.log(`     the rest of the files (JSON structure, escapes, ids, usage and other metadata): ${megabytes(fileBytes - textBytes - notText)} MB of ${megabytes(fileBytes)} MB`);
  }

  for (const [title, corpora] of views) {
    const months = new Map();
    for (const file of of(corpora)) for (const [month, aged] of file.months) { const total = months.get(month) ?? { text: 0, prose: 0 }; total.text += aged.text; total.prose += aged.prose; months.set(month, total); }
    console.log(`\n== ${title}: 6. text by the month of the entries' timestamps (all text MB, prose MB) ==`);
    console.log(`   ${[...months].sort((a, b) => a[0] < b[0] ? -1 : 1).map(([month, aged]) => `${month}: ${megabytes(aged.text)} / ${megabytes(aged.prose)}`).join('; ')}`);
  }

  // 7. By project: the directories of the main sessions, as ranks.
  const projects = new Map();
  for (const file of of(['main'])) { const project = projects.get(file.group) ?? { sessions: 0, text: 0, prose: 0 }; project.sessions += 1; project.text += file.textBytes; project.prose += file.proseBytes; projects.set(file.group, project); }
  const byText = [...projects.values()].sort((a, b) => b.text - a.text);
  const mainText = sum(byText.map((project) => project.text));
  console.log('\n== main sessions: 7. by project directory (ranks, never names) ==');
  console.log(`   project directories with a session file ${byText.length}; sessions a project: median ${quantile(byText.map((p) => p.sessions), 0.5)}, largest ${Math.max(...byText.map((p) => p.sessions))}`);
  console.log(`   text a project: median ${megabytes(quantile(byText.map((p) => p.text), 0.5))} MB, 90th percentile ${megabytes(quantile(byText.map((p) => p.text), 0.9))} MB, largest ${megabytes(byText[0].text)} MB; prose a project: median ${megabytes(quantile(byText.map((p) => p.prose), 0.5))} MB, largest ${megabytes(Math.max(...byText.map((p) => p.prose)))} MB`);
  console.log(`   share of all main text in the largest project ${share(byText[0].text, mainText)}, in the largest five ${share(sum(byText.slice(0, 5).map((p) => p.text)), mainText)}, in the largest ten ${share(sum(byText.slice(0, 10).map((p) => p.text)), mainText)}`);
  console.log(`   the ten largest, text MB (sessions): ${byText.slice(0, 10).map((p) => `${megabytes(p.text)} (${p.sessions})`).join(', ')}`);

  // 8. What attaches a subagent session to a governing session and to a project, from names of directories and headers.
  const mains = of(['main']), subagents = of(['subagent']);
  const mainIds = new Set(mains.map((f) => f.header === null ? null : f.header.id).filter((id) => id !== null));
  const projectOfCwd = new Map();
  for (const file of mains) if (file.header !== null && file.header.cwd !== null) projectOfCwd.set(file.header.cwd, file.group);
  const UUID = /[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}/g;
  const idsInNames = new Set(mains.flatMap((f) => f.name.match(UUID) ?? []));
  const rootIsSession = (file) => mainIds.has(groupNames.subagent[file.group]) || idsInNames.has(groupNames.subagent[file.group]);
  const underProject = (cwd) => { for (const known of projectOfCwd.keys()) if (cwd === known || cwd.startsWith(`${known}/`)) return true; return false; };
  const SUBAGENT_TREE = '/subagents/';
  const attachment = { total: subagents.length, rootIsMainSession: 0, cwdIsProject: 0, cwdUnderProject: 0, cwdInSubagentTree: 0, either: 0, neither: 0, headerNamesParent: 0, agentDirectoryIsOwnId: 0, noHeader: 0 };
  const rootsWithSession = new Set(), roots = new Set();
  for (const file of subagents) {
    roots.add(file.group);
    if (file.header === null) { attachment.noHeader += 1; attachment.neither += 1; continue; }
    const governed = rootIsSession(file);
    if (governed) { attachment.rootIsMainSession += 1; rootsWithSession.add(file.group); }
    const cwd = file.header.cwd === null ? '' : file.header.cwd;
    const exact = projectOfCwd.has(cwd), within = !exact && underProject(cwd);
    if (exact) attachment.cwdIsProject += 1;
    if (within) attachment.cwdUnderProject += 1;
    if (cwd.includes(SUBAGENT_TREE)) attachment.cwdInSubagentTree += 1;
    if (governed || exact || within) attachment.either += 1; else attachment.neither += 1;
    if (file.header.parent) attachment.headerNamesParent += 1;
    if (file.header.id === file.agentDirectory) attachment.agentDirectoryIsOwnId += 1;
  }
  console.log('\n== subagent sessions: 8. what attaches one to a governing session and to a project ==');
  console.log(`   subagent sessions ${attachment.total} in ${roots.size} roots; a root's directory name is the id of a main session of this host for ${attachment.rootIsMainSession} sessions (${rootsWithSession.size} roots)`);
  console.log(`   the header's working directory is that of a main session for ${attachment.cwdIsProject}; lies inside one for ${attachment.cwdUnderProject} more; lies in the subagents' own tree (a worktree) for ${attachment.cwdInSubagentTree}`);
  console.log(`   attachable by the root's name or by the working directory: ${attachment.either}; by neither: ${attachment.neither} (of them without a header: ${attachment.noHeader})`);
  console.log(`   the header names a parent session for ${attachment.headerNamesParent}; the directory above the file is the session's own id for ${attachment.agentDirectoryIsOwnId}`);
  console.log(`   main sessions whose header names a parent session: ${mains.filter((f) => f.header !== null && f.header.parent).length} of ${mains.length}`);

  console.log(`\n9. the whole census took ${((performance.now() - began) / 1000).toFixed(1)} s; peak resident memory ${megabytes(process.resourceUsage().maxRSS * 1024)} MB`);
}
