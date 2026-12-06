/**
 * The session files of a host and the text parts of their entries, as the index trial reads them. The census
 * (census.mjs) classifies the same parts under the same names, in its own code.
 */
import { closeSync, openSync, readSync, readdirSync, statSync } from 'node:fs';
import { homedir } from 'node:os';
import { join } from 'node:path';

const SESSION_SUFFIX = '.jsonl';
const LINE_FEED = 0x0a;
const READ_BYTES = 1 << 25;
export const PROSE_KINDS = new Set(['user text', 'assistant text', 'summary (compaction, branch)']);

const directories = (path) => readdirSync(path, { withFileTypes: true }).filter((item) => item.isDirectory()).map((item) => item.name);
const sessionFilesIn = (path) => readdirSync(path, { withFileTypes: true }).filter((item) => item.isFile() && item.name.endsWith(SESSION_SUFFIX)).map((item) => item.name);

/** Every session file of both trees: its corpus, its group (a project directory of the main sessions as an ordinal; null for a subagent session), its path, size and time of modification. */
export function sessionFiles() {
  const agent = join(homedir(), '.pi', 'agent');
  const files = [];
  for (const [group, project] of directories(join(agent, 'sessions')).entries()) {
    for (const name of sessionFilesIn(join(agent, 'sessions', project))) files.push({ corpus: 'main', group, path: join(agent, 'sessions', project, name) });
  }
  for (const root of directories(join(agent, 'subagents'))) {
    const sessions = join(agent, 'subagents', root, 'sessions');
    let agents;
    try { agents = directories(sessions); } catch { continue; }
    for (const agentDirectory of agents) for (const name of sessionFilesIn(join(sessions, agentDirectory))) files.push({ corpus: 'subagent', group: null, path: join(sessions, agentDirectory, name) });
  }
  for (const file of files) { const status = statSync(file.path); file.size = status.size; file.modified = status.mtimeMs; }
  return files;
}

/** The lines of a file with the byte each begins at, split at the byte 0x0A only. The file is opened read-only. */
export function* linesOf(path) {
  const descriptor = openSync(path, 'r');
  try {
    const buffer = Buffer.allocUnsafe(READ_BYTES);
    let pending = [], pendingAt = 0, position = 0;
    for (;;) {
      const read = readSync(descriptor, buffer, 0, buffer.length, null);
      if (read === 0) break;
      let from = 0;
      for (let at = buffer.indexOf(LINE_FEED, from); at >= 0 && at < read; at = buffer.indexOf(LINE_FEED, from)) {
        if (pending.length > 0) { pending.push(Buffer.from(buffer.subarray(from, at))); yield { offset: pendingAt, bytes: Buffer.concat(pending) }; pending = []; }
        else yield { offset: position + from, bytes: buffer.subarray(from, at) };
        from = at + 1;
      }
      if (from < read) { if (pending.length === 0) pendingAt = position + from; pending.push(Buffer.from(buffer.subarray(from, read))); }
      position += read;
    }
    if (pending.length > 0) yield { offset: pendingAt, bytes: Buffer.concat(pending) };
  } finally {
    closeSync(descriptor);
  }
}

/** The one line of a file that begins at `offset`. */
export function lineAt(path, offset) {
  const descriptor = openSync(path, 'r');
  try {
    const pieces = [];
    for (let position = offset, size = 1 << 16; ; size = Math.min(size * 4, READ_BYTES)) {
      const buffer = Buffer.allocUnsafe(size);
      const read = readSync(descriptor, buffer, 0, size, position);
      if (read === 0) break;
      const end = buffer.subarray(0, read).indexOf(LINE_FEED);
      if (end >= 0) { pieces.push(buffer.subarray(0, end)); break; }
      pieces.push(buffer.subarray(0, read));
      position += read;
    }
    return Buffer.concat(pieces);
  } finally {
    closeSync(descriptor);
  }
}

function* contentParts(value, kinds) {
  if (typeof value === 'string') { yield { kind: kinds.text, text: value }; return; }
  if (!Array.isArray(value)) return;
  for (const piece of value) {
    if (piece === null || typeof piece !== 'object') continue;
    if (piece.type === 'text') yield { kind: kinds.text, text: piece.text };
    else if (piece.type === 'thinking') yield { kind: kinds.thinking, text: piece.thinking };
    else if (piece.type === 'toolCall') yield { kind: kinds.call, text: JSON.stringify(piece.arguments === undefined ? null : piece.arguments) };
  }
}
const one = (kind) => ({ text: kind, thinking: kind, call: kind });

/** The text parts of one entry, in a fixed order: the place of a part in this order is the part's ordinal. A part whose text is no string is passed over by the caller. */
export function* partsOf(entry) {
  if (entry === null || typeof entry !== 'object' || entry.type === 'session') return;
  if (entry.type === 'message') {
    const message = entry.message === null || typeof entry.message !== 'object' ? {} : entry.message;
    if (message.role === 'user') yield* contentParts(message.content, one('user text'));
    else if (message.role === 'assistant') yield* contentParts(message.content, { text: 'assistant text', thinking: 'assistant thinking', call: 'tool call arguments' });
    else if (message.role === 'toolResult') yield* contentParts(message.content, one('tool result text'));
    else if (message.role === 'bashExecution') { yield { kind: 'user bash command and output', text: message.command }; yield { kind: 'user bash command and output', text: message.output }; }
    else if (message.role === 'system') {
      yield* contentParts(message.content, one('system message text'));
      if (message.sections !== null && typeof message.sections === 'object') for (const section of Object.values(message.sections)) yield { kind: 'system prompt section', text: typeof section === 'string' ? section : JSON.stringify(section) };
      if (Array.isArray(message.toolsAdded)) for (const tool of message.toolsAdded) yield { kind: 'tool declaration (JSON)', text: JSON.stringify(tool) };
    } else if (message.role === 'custom') yield* contentParts(message.content, one('custom message'));
  } else if (entry.type === 'compaction' || entry.type === 'branch_summary') {
    yield { kind: 'summary (compaction, branch)', text: entry.summary };
  } else if (entry.type === 'custom') {
    if (entry.data !== undefined) yield { kind: 'custom entry (JSON)', text: JSON.stringify(entry.data) };
  } else if (entry.type === 'custom_message') {
    yield* contentParts(entry.content, one('custom message'));
  } else if (entry.type === 'context_edit') {
    if (entry.replacement !== null && typeof entry.replacement === 'object') yield* contentParts(entry.replacement.content, one('context edit replacement'));
  } else if (entry.type === 'label') {
    if (typeof entry.label === 'string') yield { kind: 'label or session name', text: entry.label };
  } else if (entry.type === 'session_info') {
    if (typeof entry.name === 'string') yield { kind: 'label or session name', text: entry.name };
  }
}
