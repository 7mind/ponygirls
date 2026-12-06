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
export const SECTIONS = ['objective', 'procedure', 'observation', 'outcome', 'learning', 'decision'] as const;
export type Section = typeof SECTIONS[number];
export const BASES = ['observed', 'reported', 'hypothesis', 'decision'] as const;
export type Basis = typeof BASES[number];
export const EPISODE_KINDS = ['experiment', 'investigation', 'deployment', 'blocker', 'discovery'] as const;
export type EpisodeKind = typeof EPISODE_KINDS[number];
export const EPISODE_STATUSES = ['ongoing', 'succeeded', 'failed', 'inconclusive', 'blocked', 'interrupted'] as const;
export type EpisodeStatus = typeof EPISODE_STATUSES[number];
export interface Claim { section: Section; basis: Basis; text: string; evidence: string[] }
export interface Proposal { episodeId: string | null; expectedRevision: number; title: string; kind: EpisodeKind; status: EpisodeStatus; claims: Claim[] }
export interface Revision extends Omit<Proposal, 'episodeId' | 'expectedRevision'> {
  episodeId: string; revision: number; owner: string; recordedAt: string;
}
export interface Batch { id: string; owner: string; epoch: number; evidence: Evidence[]; gaps: string[] }
export interface ReceiptMeta { provider: string; model: string; thinking: string; objective: string; usage: unknown; attemptId?: string; chronicle?: import('./chronicle-model.ts').ChronicleBinding }

export function object(value: unknown): Record<string, unknown> {
  if (typeof value !== 'object' || value === null || Array.isArray(value)) throw new Error('Expected an object');
  return value as Record<string, unknown>;
}
export function exactObject(value: unknown, keys: readonly string[]): Record<string, unknown> {
  const result = object(value);
  if (Object.keys(result).length !== keys.length || !keys.every(key => Object.hasOwn(result, key))) throw new Error('Unexpected object fields');
  return result;
}
export function text(value: unknown, name: string, max: number): string {
  if (typeof value !== 'string' || !value.trim() || value.length > max || value.includes('\0')) throw new Error(`Invalid ${name}`);
  return value;
}
function choice<T extends string>(value: unknown, name: string, values: readonly T[]): T {
  if (typeof value !== 'string' || !values.includes(value as T)) throw new Error(`Invalid ${name}`);
  return value as T;
}
/** What the journal accepts at a commit. The answer of a model is read elsewhere (`parseAnswer`); this guards the journal itself. */
export function validateProposals(value: unknown, allowedEvidence: ReadonlySet<string>): Proposal[] {
  if (!Array.isArray(value) || value.length > MAX_PROPOSALS) throw new Error('Expected a bounded proposals array');
  const seen = new Set<string>();
  return value.map(raw => {
    const p = exactObject(raw, ['episodeId', 'expectedRevision', 'title', 'kind', 'status', 'claims']);
    const episodeId = p.episodeId === null ? null : text(p.episodeId, 'episode ID', MAX_EPISODE_ID_CHARS);
    if (typeof p.expectedRevision !== 'number' || !Number.isSafeInteger(p.expectedRevision) || p.expectedRevision < 0 || (episodeId === null && p.expectedRevision !== 0)) throw new Error('Invalid expected revision');
    if (episodeId !== null && seen.has(episodeId)) throw new Error('Duplicate episode update');
    if (episodeId !== null) seen.add(episodeId);
    if (!Array.isArray(p.claims) || p.claims.length === 0 || p.claims.length > MAX_CLAIMS_PER_PROPOSAL) throw new Error('Expected bounded nonempty claims');
    const claims = p.claims.map((rawClaim): Claim => {
      const c = exactObject(rawClaim, ['section', 'basis', 'text', 'evidence']);
      if (!Array.isArray(c.evidence) || c.evidence.length === 0 || c.evidence.length > MAX_BATCH_EVENTS || !c.evidence.every(e => typeof e === 'string' && allowedEvidence.has(e))) throw new Error('Unknown or missing evidence');
      return { section: choice(c.section, 'section', SECTIONS), basis: choice(c.basis, 'basis', BASES), text: text(c.text, 'claim', MAX_CLAIM_CHARS), evidence: [...new Set(c.evidence as string[])] };
    });
    return { episodeId, expectedRevision: p.expectedRevision, title: text(p.title, 'title', MAX_TITLE_CHARS),
      kind: choice(p.kind, 'kind', EPISODE_KINDS), status: choice(p.status, 'status', EPISODE_STATUSES), claims };
  });
}
