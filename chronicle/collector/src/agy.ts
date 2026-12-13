import { basename, dirname } from 'node:path';
import { object, string, type JsonObject } from './domain.ts';

export const AGY_FULL = 'transcript_full.jsonl';
export const AGY_FALLBACK = 'transcript.jsonl';
const agyLogName = (name: string): boolean => name === AGY_FULL || name === AGY_FALLBACK;
export const agyConversationName = (name: string): boolean => /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(name);

/** Both views of a conversation live in the same UUID directory. The filename is not part of the identity. */
export function agyTranscriptId(path: string): string | null {
  const logs = dirname(path); const generated = dirname(logs); const id = basename(dirname(generated));
  return agyLogName(basename(path)) && basename(logs) === 'logs' && basename(generated) === '.system_generated' && agyConversationName(id) ? id : null;
}

const OPEN = '<USER_REQUEST>';
const CLOSE = '</USER_REQUEST>';
function userText(content: string): string {
  const start = content.indexOf(OPEN);
  if (start !== -1) {
    const end = content.lastIndexOf(CLOSE);
    return end < start + OPEN.length ? '' : content.slice(start + OPEN.length, end).trim();
  }
  return content.startsWith('<ADDITIONAL_METADATA>') ? '' : content;
}

/** One normalized message per step. Raw keeps other valid steps, reasoning, and tool details, subject to privacy. */
export function agyMessage(row: JsonObject): { role: string; content: string } | null {
  const content = string(row['content'])?.trim() ?? '';
  const error = string(row['error'])?.trim() ?? '';
  switch (row['type']) {
    case 'USER_INPUT': return { role: 'user', content: userText(content) };
    case 'PLANNER_RESPONSE': {
      const calls = Array.isArray(row['tool_calls']) ? row['tool_calls'].flatMap(call => {
        if (!object(call) || typeof call['name'] !== 'string') return [];
        const args = call['args'];
        return [`tool_call ${call['name']} ${typeof args === 'string' ? args : JSON.stringify(args ?? {})}`];
      }) : [];
      if (content === '' && calls.length === 0) return { role: 'reasoning', content: string(row['thinking'])?.trim() ?? '' };
      return { role: 'assistant', content: [content, ...calls].filter(Boolean).join('\n') };
    }
    case 'GENERIC': return { role: 'toolResult', content: content.replace(/^(?:(?:Created|Completed) At: [^\n]*(?:\n|$))+/, '').trim() || error };
    case 'ERROR_MESSAGE': return { role: 'system', content: error || content };
    default: return null;
  }
}
