import { ProposalValidationError } from './validation.ts';

export const MAX_EVENT_CHARS = 48000;
export const MAX_BATCH_CHARS = 96000;
export const MAX_BATCH_EVENTS = 48;
export const MAX_PROPOSALS = 12;
export const MAX_CLAIMS_PER_PROPOSAL = 30;
export const MAX_EPISODE_ID_CHARS = 100;
export const MAX_TITLE_CHARS = 300;
export const MAX_CLAIM_CHARS = 8000;
export const MAX_OUTPUT_CHARS = 48000;
export const MAX_PENDING_EVENTS = 10000;

export interface Evidence {
  ref: string;
  digest: string;
  nativeSessionId: string;
  entryId: string;
  parentId: string | null;
  actor: string;
  at: string;
  text: string;
  gaps: string[];
}
export interface SourceCursor { sourceId: string; offset: number }
export interface CaptureState { enabled: boolean; epoch: number; cursors: SourceCursor[]; gaps: string[] }
export type Section = 'objective' | 'procedure' | 'observation' | 'outcome' | 'learning' | 'decision';
export type Basis = 'observed' | 'reported' | 'hypothesis' | 'decision';
export type EpisodeKind = 'experiment' | 'investigation' | 'deployment' | 'blocker' | 'discovery';
export type EpisodeStatus = 'ongoing' | 'succeeded' | 'failed' | 'inconclusive' | 'blocked' | 'interrupted';
export interface Claim { section: Section; basis: Basis; text: string; evidence: string[] }
export interface Proposal { episodeId: string | null; expectedRevision: number; title: string; kind: EpisodeKind; status: EpisodeStatus; claims: Claim[] }
export interface Revision extends Omit<Proposal, 'episodeId' | 'expectedRevision'> {
  episodeId: string; revision: number; owner: string; recordedAt: string;
}
export interface Batch { id: string; owner: string; epoch: number; evidence: Evidence[]; gaps: string[] }
export interface ReceiptMeta { provider: string; model: string; thinking: string; objective: string; usage: unknown; attemptId?: string; chronicle?: import('./chronicle-model.ts').ChronicleBinding }

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}
export function object(value: unknown): Record<string, unknown> {
  if (!isRecord(value)) throw new Error('Expected an object');
  return value;
}
export function exactObject(value: unknown, keys: readonly string[]): Record<string, unknown> {
  const result = object(value);
  if (Object.keys(result).length !== keys.length || !keys.every(key => Object.hasOwn(result, key))) throw new Error('Unexpected object fields');
  return result;
}
function validText(value: unknown, max: number): value is string {
  return typeof value === 'string' && Boolean(value.trim()) && value.length <= max && !value.includes('\0');
}
export function text(value: unknown, name: string, max: number): string {
  if (!validText(value, max)) throw new Error(`Invalid ${name}`);
  return value;
}
export function validationObject(value: unknown, keys: readonly string[], path: string): Record<string, unknown> {
  if (!isRecord(value)) throw new ProposalValidationError('expected-object', path);
  for (const key of keys) if (!Object.hasOwn(value, key)) throw new ProposalValidationError('missing-field', `${path}.${key}`);
  if (Object.keys(value).length !== keys.length) throw new ProposalValidationError('unexpected-fields', path);
  return value;
}
function validationArray(value: unknown, min: number, max: number, path: string): unknown[] {
  if (!Array.isArray(value)) throw new ProposalValidationError('expected-array', path);
  if (value.length < min) throw new ProposalValidationError('too-few-items', path);
  if (value.length > max) throw new ProposalValidationError('too-many-items', path);
  return value;
}
function validationText(value: unknown, max: number, path: string): string {
  if (!validText(value, max)) throw new ProposalValidationError('invalid-text', path);
  return value;
}
function choice<T extends string>(value: unknown, path: string, values: readonly T[]): T {
  if (typeof value !== 'string' || !values.includes(value as T)) throw new ProposalValidationError('invalid-choice', path);
  return value as T;
}
export function validateProposals(value: unknown, allowedEvidence: ReadonlySet<string>): Proposal[] {
  const seen = new Set<string>();
  return validationArray(value, 0, MAX_PROPOSALS, '$.proposals').map((raw, index) => {
    const path = `$.proposals[${index}]`;
    const p = validationObject(raw, ['episodeId', 'expectedRevision', 'title', 'kind', 'status', 'claims'], path);
    const episodeId = p.episodeId === null ? null : validationText(p.episodeId, MAX_EPISODE_ID_CHARS, `${path}.episodeId`);
    if (typeof p.expectedRevision !== 'number' || !Number.isSafeInteger(p.expectedRevision) || p.expectedRevision < 0) {
      throw new ProposalValidationError('invalid-revision', `${path}.expectedRevision`);
    }
    if (episodeId === null && p.expectedRevision !== 0) throw new ProposalValidationError('new-episode-revision', `${path}.expectedRevision`);
    if (episodeId !== null && seen.has(episodeId)) throw new ProposalValidationError('duplicate-episode', `${path}.episodeId`);
    if (episodeId !== null) seen.add(episodeId);
    const claims = validationArray(p.claims, 1, MAX_CLAIMS_PER_PROPOSAL, `${path}.claims`).map((rawClaim, claimIndex) => {
      const claimPath = `${path}.claims[${claimIndex}]`;
      const c = validationObject(rawClaim, ['section', 'basis', 'text', 'evidence'], claimPath);
      const evidencePath = `${claimPath}.evidence`;
      const evidence = validationArray(c.evidence, 1, MAX_BATCH_EVENTS, evidencePath).map((ref, i) => {
        if (typeof ref !== 'string' || !allowedEvidence.has(ref)) throw new ProposalValidationError('invalid-evidence-reference', `${evidencePath}[${i}]`);
        return ref;
      });
      return { section: choice(c.section, `${claimPath}.section`, ['objective', 'procedure', 'observation', 'outcome', 'learning', 'decision']),
        basis: choice(c.basis, `${claimPath}.basis`, ['observed', 'reported', 'hypothesis', 'decision']),
        text: validationText(c.text, MAX_CLAIM_CHARS, `${claimPath}.text`), evidence: [...new Set(evidence)] };
    });
    return { episodeId, expectedRevision: p.expectedRevision, title: validationText(p.title, MAX_TITLE_CHARS, `${path}.title`),
      kind: choice(p.kind, `${path}.kind`, ['experiment', 'investigation', 'deployment', 'blocker', 'discovery']),
      status: choice(p.status, `${path}.status`, ['ongoing', 'succeeded', 'failed', 'inconclusive', 'blocked', 'interrupted']), claims };
  });
}
