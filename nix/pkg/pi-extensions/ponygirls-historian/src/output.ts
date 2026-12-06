import { EPISODE_KINDS, EPISODE_STATUSES, MAX_CLAIMS_PER_PROPOSAL, MAX_CLAIM_CHARS, MAX_PROPOSALS, MAX_TITLE_CHARS,
  type Basis, type Batch, type Claim, type EpisodeKind, type EpisodeStatus, type Evidence, type Proposal, type Revision, type Section } from './model.ts';
import { isToolOutput } from './evidence.ts';
import { ProposalValidationError, type ResponseValidationRule } from './validation.ts';

// The contract with the model. What it reads and what it writes is plain text in which nothing is escaped: the
// journal's records are rendered as indented text, and the answer is read line by line. The journal's identities and
// bookkeeping stay in code: an event is e1, e2, ... in the order of the batch, a recent episode is E1, E2, ... in the
// order given, and the revision that an update expects, the section and the basis of a claim are derived, not asked for.
export const NEW_EPISODE = 'new';
export const NOTHING = 'NOTHING';
export const CLAIM_TYPES = ['objective', 'procedure', 'observation', 'outcome', 'hypothesis', 'learning', 'decision'] as const;
export type ClaimType = typeof CLAIM_TYPES[number];

export interface Handles { readonly evidence: ReadonlyMap<string, Evidence>; readonly episodes: ReadonlyMap<string, Revision> }
export function handles(batch: Batch, recent: readonly Revision[]): Handles {
  return { evidence: new Map(batch.evidence.map((e, i) => [`e${i + 1}`, e])), episodes: new Map(recent.map((r, i) => [`E${i + 1}`, r])) };
}
function claimType(claim: Claim): ClaimType {
  return claim.basis === 'hypothesis' ? 'hypothesis' : claim.basis === 'decision' || claim.section === 'decision' ? 'decision' : claim.section;
}
/** A claim rests on observation when it cites what a tool returned; a hypothesis and a decision are the model's to name. */
function sectionAndBasis(type: ClaimType, cited: readonly Evidence[]): { section: Section; basis: Basis } {
  if (type === 'hypothesis') return { section: 'learning', basis: 'hypothesis' };
  if (type === 'decision') return { section: 'decision', basis: 'decision' };
  return { section: type, basis: cited.some(isToolOutput) ? 'observed' : 'reported' };
}

// Every character that a reader may take for the end of a line ends one here, in what is written and in what is read:
// recorded content cannot put text at the left margin, where only the lines written by this module begin, and a line of
// an answer holds nothing that would end it for another reader.
const LINE_END = /\r\n|[\n\r\v\f\u0085\u2028\u2029]/u;
const oneLine = (value: string): string => value.split(LINE_END).join(' ');
/**
 * A value as indented lines. A string is written as it is, so that what it holds can be copied without unescaping.
 * `prefix` begins the first line; `indent` is where the lines inside the value begin, deeper than whatever names it.
 */
function dump(prefix: string, value: unknown, indent: string, lines: string[]): void {
  if (typeof value === 'string') {
    const parts = value.split(LINE_END);
    if (parts.length === 1) lines.push(`${prefix}${value === '' ? '""' : value}`);
    else { lines.push(`${prefix}|`); for (const part of parts) lines.push(part === '' ? '' : `${indent}${part}`); }
  } else if (Array.isArray(value) && value.length > 0) {
    if (prefix.trim() !== '') lines.push(prefix.trimEnd());
    for (const item of value) dump(`${indent}- `, item, `${indent}  `, lines);
  } else if (typeof value === 'object' && value !== null && !Array.isArray(value) && Object.keys(value).length > 0) {
    // The members of a list item, and of the value at the top, begin on its first line.
    const inline = prefix.trim() === '' || prefix.endsWith('- ');
    if (!inline) lines.push(prefix.trimEnd());
    Object.entries(value).forEach(([key, member], i) => dump(`${inline && i === 0 ? prefix : indent}${oneLine(key)}: `, member, `${indent}  `, lines));
  } else lines.push(`${prefix}${JSON.stringify(value)}`);
}
/** How deep a recorded message may nest and still be shown as indented text. The deepest of 12,304 events of real sessions had 8 levels. */
export const MAX_SHOWN_DEPTH = 16;
const AS_JSON = 'message as JSON, escaped';
/** The deepest nesting of arrays and objects in a JSON text, also in one that was cut. Brackets inside a string are content. */
function nesting(json: string): number {
  let deepest = 0, depth = 0, quoted = false;
  for (let i = 0; i < json.length; i++) {
    const c = json[i];
    if (quoted) { if (c === '\\') i++; else if (c === '"') quoted = false; }
    else if (c === '"') quoted = true;
    else if (c === '{' || c === '[') deepest = Math.max(deepest, ++depth);
    else if (c === '}' || c === ']') depth--;
  }
  return deepest;
}
/**
 * The message of an event, or null when it cannot be shown as indented text. The text of an event is the JSON of its
 * message. One that was cut for its length is not JSON any more, and one that nests deeper than the bound would be
 * written with an indentation that grows with every level: both are shown as the JSON text they are, under a name that says so.
 */
function recorded(e: Evidence): { readonly message: unknown } | null {
  if (nesting(e.text) > MAX_SHOWN_DEPTH) return null;
  try { return { message: JSON.parse(e.text) }; } catch { return null; }
}
const CONTENT = '  ';
/** The user message of a request: the recent episodes, the gaps of the capture and the batch, under the names of `h`. */
export function requestText(batch: Batch, h: Handles): string {
  const lines: string[] = ['EPISODES'];
  if (h.episodes.size === 0) lines.push('(none)');
  for (const [id, r] of h.episodes) {
    lines.push(`${id} | ${r.kind} | ${r.status} | ${oneLine(r.title)}`);
    // Under the type names that an answer uses: shown `observation:`, a model that continues the episode wrote `observation e3:`.
    for (const claim of r.claims) dump(`${CONTENT}${claimType(claim).toUpperCase()}: `, claim.text, `${CONTENT}  `, lines);
  }
  lines.push('', 'COVERAGE GAPS');
  if (batch.gaps.length === 0) lines.push('(none)');
  for (const gap of batch.gaps) dump(CONTENT, gap, CONTENT, lines);
  lines.push('', 'EVIDENCE');
  for (const [id, e] of h.evidence) {
    lines.push(`${id} | ${oneLine(e.at)} | ${oneLine(e.actor)}`);
    const shown = recorded(e);
    if (shown === null) dump(`${CONTENT}${AS_JSON}: `, e.text, `${CONTENT}  `, lines); else dump(CONTENT, shown.message, CONTENT, lines);
    for (const gap of e.gaps) dump(`${CONTENT}gap: `, gap, `${CONTENT}  `, lines);
  }
  return lines.join('\n');
}

/** The first half of a character at the end of a text: what a cut that counts UTF-16 units can leave. */
const SPLIT_CHARACTER = /[\uD800-\uDBFF]$/;
/** What the journal accepts as a title at a commit (`text` in model.ts), so that an answer is refused here, with its line. */
const usableTitle = (title: string): boolean => title.trim() !== '' && title.length <= MAX_TITLE_CHARS && !title.includes('\0');
/**
 * The title that an update keeps when it gives none: the episode's. A stored title can be longer than the bound, because
 * redaction at its commit lengthened it; only then is it cut, and the half of a character that the cut would leave goes
 * with it. A title that the bound does not cut is kept as it is.
 */
function keptTitle(stored: string): string | undefined {
  const kept = stored.length <= MAX_TITLE_CHARS ? stored : stored.slice(0, MAX_TITLE_CHARS).replace(SPLIT_CHARACTER, '');
  return usableTitle(kept) ? kept : undefined;
}
const HEADER = /^(EPISODE|TITLE|KIND|STATUS)(?:\s*:\s*|\s+|$)(.*)$/u;
// The type of a claim is read in any case, each letter spelled out in both: under the flag `i` a pattern of the mode `u`
// also matches letters that only fold to these (the long s for `s`), and the word would be none of the seven.
const TYPES = CLAIM_TYPES.map(type => [...type].map(letter => `[${letter}${letter.toUpperCase()}]`).join('')).join('|');
// Each pattern reads a line in time linear in its length. Between two ids there is a comma or blanks, as alternatives:
// two optional runs of blanks side by side would make a long run cost its length squared. And "." matches every
// character of a line, because every character that it does not match has ended the line: the rest of a line never fails.
// Nothing else at the start of a line is read in any case: a field name and an id are written as they are shown.
const CLAIM = new RegExp(String.raw`^(${TYPES})\s+(e\d+(?:(?:\s*,\s*|\s+)e\d+)*)\s*:\s*(.*)$`, 'u');
const UNCITED = new RegExp(String.raw`^(?:${TYPES})\s*:`, 'u');
interface Entry { readonly line: number; readonly episode: string; title?: string; kind?: EpisodeKind; status?: EpisodeStatus; readonly claims: Claim[] }
/**
 * The answer as proposals for the journal. Every line that is not empty is one item of the contract; an entry is an
 * EPISODE line and the lines up to the next one, in any order; an answer without entries is the word NOTHING. Nothing
 * is repaired or skipped: an answer with a line outside the contract or an incomplete entry is refused whole.
 */
export function parseAnswer(answer: string, h: Handles): Proposal[] {
  const refuse = (rule: ResponseValidationRule, line: number): never => { throw new ProposalValidationError(rule, line); };
  const entries: Entry[] = []; let nothing = false;
  answer.split(LINE_END).forEach((raw, index) => {
    const line = raw.trim(); const n = index + 1;
    if (line === '') return;
    if (nothing || (line === NOTHING && entries.length > 0)) refuse('unknown-line', n);
    if (line === NOTHING) { nothing = true; return; }
    const header = HEADER.exec(line);
    if (header !== null && header[1] === 'EPISODE') {
      if (header[2] !== NEW_EPISODE && !h.episodes.has(header[2])) refuse('invalid-choice', n);
      if (header[2] !== NEW_EPISODE && entries.some(entry => entry.episode === header[2])) refuse('duplicate-episode', n);
      if (entries.length === MAX_PROPOSALS) refuse('too-many-items', n);
      entries.push({ line: n, episode: header[2], claims: [] });
      return;
    }
    const claim = header === null ? CLAIM.exec(line) ?? refuse(UNCITED.test(line) ? 'missing-evidence' : 'unknown-line', n) : null;
    const entry = entries.at(-1) ?? refuse('outside-entry', n);
    if (claim !== null) {
      const cited = [...new Set(claim[2].split(/[\s,]+/u).map(id => h.evidence.get(id) ?? refuse('invalid-evidence-reference', n)))];
      if (entry.claims.length === MAX_CLAIMS_PER_PROPOSAL) refuse('too-many-items', n);
      if (claim[3] === '' || claim[3].length > MAX_CLAIM_CHARS || claim[3].includes('\0')) refuse('invalid-text', n);
      const type = CLAIM_TYPES.find(candidate => candidate === claim[1].toLowerCase()) ?? refuse('unknown-line', n);
      entry.claims.push({ ...sectionAndBasis(type, cited), text: claim[3], evidence: cited.map(e => e.ref) });
      return;
    }
    const [, name, value] = header!;
    if ((name === 'TITLE' ? entry.title : name === 'KIND' ? entry.kind : entry.status) !== undefined) refuse('duplicate-field', n);
    if (name === 'TITLE') {
      if (!usableTitle(value)) refuse('invalid-text', n);
      entry.title = value;
    } else if (name === 'KIND') entry.kind = EPISODE_KINDS.find(kind => kind === value) ?? refuse('invalid-choice', n);
    else entry.status = EPISODE_STATUSES.find(status => status === value) ?? refuse('invalid-choice', n);
  });
  if (!nothing && entries.length === 0) refuse('empty-answer', 1);
  return entries.map(entry => {
    // An update that gives no title or kind keeps the ones that the episode has; its status is always stated.
    const existing = h.episodes.get(entry.episode);
    const title = entry.title ?? (existing === undefined ? undefined : keptTitle(existing.title)) ?? refuse('missing-field', entry.line);
    const kind = entry.kind ?? existing?.kind ?? refuse('missing-field', entry.line);
    const status = entry.status ?? refuse('missing-field', entry.line);
    if (entry.claims.length === 0) refuse('too-few-items', entry.line);
    return { episodeId: existing === undefined ? null : existing.episodeId, expectedRevision: existing === undefined ? 0 : existing.revision,
      title, kind, status, claims: entry.claims };
  });
}
