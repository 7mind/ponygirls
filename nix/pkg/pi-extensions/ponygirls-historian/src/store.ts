import { constants, existsSync, closeSync, openSync, fchmodSync, fstatSync, mkdirSync, lstatSync, chmodSync, writeFileSync, renameSync, unlinkSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { randomUUID } from 'node:crypto';
import { DatabaseSync } from 'node:sqlite';
import { enableWal } from '@ponygirls/pi-search';
import { digest, redact } from './evidence.ts';
import { projectDisplayName } from '../../ponygirls-inbox/src/project.ts';
import { CHRONICLE_MAX_ATTEMPTS, chronicleTarget, summaryDocument, type ChronicleBinding, type ChroniclePending, type ChronicleReceipt, type ChronicleStatus } from './chronicle-model.ts';
import { FAILURE_MESSAGES, MAX_RESPONSE_FAILURES, type Attempt, type AttemptFinish, type AttemptSummary, type ResponseFailureReceipt } from './attempt.ts';
import { copyValidationDiagnostic } from './validation.ts';
import type { WorkerModel } from './worker.ts';
import { text, object, BASES, EPISODE_KINDS, EPISODE_STATUSES, MAX_BATCH_CHARS, MAX_BATCH_EVENTS, MAX_PENDING_EVENTS, SECTIONS, validateProposals,
  type Batch, type CaptureState, type EpisodeKind, type EpisodeStatus, type Evidence, type Proposal, type ReceiptMeta, type Revision, type SourceCursor } from './model.ts';

function privatePath(path: string): string {
  if (path === ':memory:') return path;
  const absolute = resolve(path); const dir = dirname(absolute);
  mkdirSync(dir, { recursive: true, mode: 0o700 });
  if (!lstatSync(dir).isDirectory()) throw new Error('Historian directory must not be a symlink');
  chmodSync(dir, 0o700);
  // Closing any descriptor for the inode drops this process's POSIX locks, even
  // those held by SQLite on another connection. Leave private files to SQLite.
  const existing = lstatSync(absolute, { throwIfNoEntry: false });
  if (existing !== undefined) {
    if (!existing.isFile()) throw new Error('Historian database must be a regular file');
    if ((existing.mode & 0o7777) === 0o600) return absolute;
  }
  const fd = openSync(absolute, constants.O_CREAT | constants.O_RDWR | constants.O_NOFOLLOW, 0o600);
  try { if (!fstatSync(fd).isFile()) throw new Error('Historian database must be a regular file'); fchmodSync(fd, 0o600); }
  finally { closeSync(fd); }
  return absolute;
}

export const SETTINGS_LOCK_TIMEOUT_MS = 5000;
const SESSION_LOCK_TIMEOUT_MS = 0;
const SQLITE_BUSY = 5;
const SQLITE_LOCKED = 6;
const SQLITE_PRIMARY_CODE_MASK = 0xff;
const HAS_VALIDATION_DIAGNOSTIC = "json_type(body, '$.validation') = 'object'";
const VALIDATION_SEQUENCE = "json_extract(body, '$.validationSequence')";
type SettingsLockScope = 'global' | 'project' | 'Chronicle';

function lockContention(cause: unknown): boolean {
  if (!(cause instanceof Error) || !('errcode' in cause) || typeof cause.errcode !== 'number') return false;
  const code = cause.errcode & SQLITE_PRIMARY_CODE_MASK;
  return code === SQLITE_BUSY || code === SQLITE_LOCKED;
}
/** The lock has another holder: nothing is wrong with the lock itself. */
export class LockHeld extends Error {}
function acquireLock(directory: string, key: string, timeout: number, context: string): () => void {
  const db = new DatabaseSync(privatePath(join(directory, `session-${digest(key)}.lock.sqlite`)));
  try { db.exec(`PRAGMA busy_timeout=${timeout}; BEGIN EXCLUSIVE;`); }
  catch (cause) {
    db.close();
    if (!lockContention(cause)) throw new Error(`${context} lock acquisition failed`, { cause });
    throw new LockHeld(timeout === SESSION_LOCK_TIMEOUT_MS ? `${context} is already owned by another process` : `${context} lock timed out after ${timeout}ms`, { cause });
  }
  let held = true;
  return () => { if (held) { held = false; db.exec('ROLLBACK'); db.close(); } };
}
/** A separate SQLite transaction holds an OS-backed per-session lock; process death releases it. */
export function acquireSessionLock(directory: string, sessionId: string): () => void {
  return acquireLock(directory, sessionId, SESSION_LOCK_TIMEOUT_MS, 'Historian session');
}
export function acquireSettingsLock(directory: string, key: string, scope: SettingsLockScope): () => void {
  return acquireLock(directory, key, SETTINGS_LOCK_TIMEOUT_MS, `Historian ${scope} settings`);
}

/** Where a piece of evidence came from, as the journal's Markdown names it; never its body. */
export interface EvidenceSource { at: string; actor: string; session: string }
export interface EpisodeRevision { readonly latest: number; readonly revision: Revision | null }
/** The episodes of a journal as a reader of them sees it; nothing here writes. */
export interface JournalReader {
  /** The latest revision of every episode, the newest first. */
  latest(): Revision[];
  /**
   * One revision of an episode, the latest for null, with the number of the episode's latest revision, both of one
   * state of the journal. `revision` is null where the episode has no such revision; the answer is null for an
   * episode that the journal does not have.
   */
  episodeRevision(episodeId: string, revision: number | null): EpisodeRevision | null;
  /** Throws, naming nothing of the record, where the journal holds no well-formed source for the reference. */
  evidenceSource(ref: string): EvidenceSource;
}

/** An episode as a list shows it: its latest revision without its claims. */
export interface EpisodeHead {
  readonly episodeId: string; readonly title: string; readonly kind: EpisodeKind; readonly status: EpisodeStatus;
  /** The number of its latest revision, which is how many revisions it has. */
  readonly revision: number;
  readonly recordedAt: string;
}
/**
 * The journal as a pane of its episodes reads it; nothing here writes. What these reads return is checked: a revision
 * with a value that this build does not know, as a later build may have written it, is refused and not drawn as
 * something else. The refusal names nothing of the record.
 */
export interface JournalBrowser {
  /** The sequence number of the revision written last, 0 without one: it changes whenever the journal gains a revision. */
  lastSequence(): number;
  /** The latest revision of every episode without its claims, the newest first; with a session, only the episodes that the session wrote a revision of. */
  episodeHeads(session: string | null): EpisodeHead[];
  /** Every revision of an episode, the newest first; none for an episode that the journal does not have. */
  revisions(episodeId: string): Revision[];
  /** Throws, naming nothing of the record, where the journal holds no well-formed source for the reference. */
  evidenceSource(ref: string): EvidenceSource;
}

const INVALID_RETAINED_REVISION = 'Invalid retained revision';
/** The checks of what a pane reads. A text is not held to the bounds of an answer: redaction at the commit may have made it longer. */
const retained = {
  text(value: unknown): string { if (typeof value !== 'string') throw new Error(INVALID_RETAINED_REVISION); return value; },
  instant(value: unknown): string { const at = retained.text(value); if (!Number.isFinite(Date.parse(at))) throw new Error(INVALID_RETAINED_REVISION); return at; },
  number(value: unknown): number { if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 1) throw new Error(INVALID_RETAINED_REVISION); return value; },
  choice<T extends string>(value: unknown, values: readonly T[]): T {
    const found = values.find(candidate => candidate === value);
    if (found === undefined) throw new Error(INVALID_RETAINED_REVISION);
    return found;
  },
  list(value: unknown): unknown[] { if (!Array.isArray(value)) throw new Error(INVALID_RETAINED_REVISION); return value; },
};
function retainedRevision(body: string): Revision {
  let revision: Record<string, unknown>;
  try { revision = object(JSON.parse(body)); } catch { throw new Error(INVALID_RETAINED_REVISION); }
  return {
    episodeId: retained.text(revision.episodeId), revision: retained.number(revision.revision), owner: retained.text(revision.owner), recordedAt: retained.instant(revision.recordedAt),
    title: retained.text(revision.title), kind: retained.choice(revision.kind, EPISODE_KINDS), status: retained.choice(revision.status, EPISODE_STATUSES),
    claims: retained.list(revision.claims).map(raw => {
      let claim: Record<string, unknown>;
      try { claim = object(raw); } catch { throw new Error(INVALID_RETAINED_REVISION); }
      return { section: retained.choice(claim.section, SECTIONS), basis: retained.choice(claim.basis, BASES), text: retained.text(claim.text), evidence: retained.list(claim.evidence).map(retained.text) };
    }),
  };
}

export class JournalStore implements JournalReader, JournalBrowser {
  private readonly db: DatabaseSync;
  private readonly path: string;
  private closed = false;
  constructor(path: string, project: string) {
    this.path = privatePath(path); this.db = new DatabaseSync(this.path);
    try {
      this.db.exec('PRAGMA busy_timeout=5000; PRAGMA foreign_keys=ON; PRAGMA synchronous=FULL; PRAGMA secure_delete=ON;');
      // The integrity scan needs a consistent read, not the project's only write slot.
      const checks = this.db.prepare('PRAGMA quick_check').all();
      if (checks.length !== 1 || checks[0].quick_check !== 'ok') throw new Error('Historian integrity check failed');
      this.transaction(() => {
        const version = this.db.prepare('PRAGMA user_version').get()!.user_version;
        if (version !== 0 && version !== 1 && version !== 2 && version !== 3) throw new Error(`Unsupported Historian schema ${version}`);
        if (version === 0) {
          if (this.db.prepare("SELECT name FROM sqlite_schema WHERE name NOT LIKE 'sqlite_%'").all().length) throw new Error('Unversioned nonempty Historian database');
          this.db.exec(`
            CREATE TABLE identity(project TEXT NOT NULL) STRICT;
            CREATE TABLE projection(id INTEGER PRIMARY KEY CHECK(id=1), dirty INTEGER NOT NULL) STRICT;
            INSERT INTO projection VALUES(1,1);
            CREATE TABLE owners(owner TEXT PRIMARY KEY, state TEXT NOT NULL) STRICT;
            CREATE TABLE evidence(ref TEXT PRIMARY KEY, digest TEXT NOT NULL, body TEXT) STRICT;
            CREATE TABLE queue(seq INTEGER PRIMARY KEY, owner TEXT NOT NULL, ref TEXT NOT NULL UNIQUE REFERENCES evidence(ref), processed INTEGER NOT NULL DEFAULT 0) STRICT;
            CREATE TABLE commits(id TEXT PRIMARY KEY, body TEXT NOT NULL) STRICT;
            CREATE TABLE revisions(seq INTEGER PRIMARY KEY, episode TEXT NOT NULL, revision INTEGER NOT NULL, body TEXT NOT NULL, UNIQUE(episode, revision)) STRICT;
            PRAGMA user_version=1;
          `);
          this.db.prepare('INSERT INTO identity VALUES(?)').run(project);
        }
        if (this.db.prepare('SELECT project FROM identity').get()!.project !== project) throw new Error('Historian project identity mismatch');
        if (version < 2) this.db.exec(`
          CREATE TABLE attempts(seq INTEGER PRIMARY KEY, id TEXT NOT NULL UNIQUE, owner TEXT NOT NULL, batch TEXT NOT NULL, outcome TEXT NOT NULL, body TEXT NOT NULL) STRICT;
          CREATE INDEX attempts_owner ON attempts(owner,seq);
          CREATE UNIQUE INDEX attempts_running ON attempts(owner) WHERE outcome='running';
          PRAGMA user_version=2;
        `);
        if (version < 3) {
          this.db.exec(`
            ALTER TABLE identity ADD COLUMN journal TEXT;
            CREATE TABLE chronicle_heads(target TEXT NOT NULL, episode TEXT NOT NULL, revision INTEGER NOT NULL, session TEXT NOT NULL, PRIMARY KEY(target,episode)) STRICT;
            CREATE TABLE chronicle_outbox(seq INTEGER PRIMARY KEY, request TEXT NOT NULL UNIQUE, target TEXT NOT NULL, binding TEXT NOT NULL, episode TEXT NOT NULL, document TEXT NOT NULL, expected INTEGER, payload TEXT, attempts INTEGER NOT NULL DEFAULT 0, stopped INTEGER NOT NULL DEFAULT 0, error TEXT, receipt TEXT) STRICT;
            CREATE INDEX chronicle_pending ON chronicle_outbox(target,seq) WHERE receipt IS NULL;
            PRAGMA user_version=3;
          `);
          this.db.prepare('UPDATE identity SET journal=?').run(randomUUID());
        }
        if (typeof this.db.prepare('SELECT journal FROM identity').get()!.journal !== 'string') throw new Error('Historian journal identity missing');
        this.db.exec(`CREATE UNIQUE INDEX IF NOT EXISTS attempts_validation_tail ON attempts(${VALIDATION_SEQUENCE}) WHERE ${HAS_VALIDATION_DIAGNOSTIC}`);
        // Count every invalidation and publication, even from sessions still running the previous build.
        // The dirty bit alone can go from dirty to clean and back during one render.
        if (!this.db.prepare("SELECT 1 FROM pragma_table_info('projection') WHERE name='generation'").get()) {
          this.db.exec('ALTER TABLE projection ADD COLUMN generation INTEGER NOT NULL DEFAULT 0');
        }
        this.db.exec(`CREATE TRIGGER IF NOT EXISTS projection_changed AFTER UPDATE OF dirty ON projection
          BEGIN UPDATE projection SET generation=generation+1 WHERE id=NEW.id; END;
          UPDATE projection SET dirty=1;`);
      });
      // Journal mode persists: change it only after accepting the schema and project.
      if (this.path !== ':memory:') enableWal(this.db);
    } catch (cause) { this.db.close(); throw cause; }
  }
  private transaction<T>(work: () => T, mode: 'IMMEDIATE' | 'DEFERRED' = 'IMMEDIATE'): T {
    this.db.exec(`BEGIN ${mode}`);
    try { const result = work(); this.db.exec('COMMIT'); return result; }
    catch (error) { this.db.exec('ROLLBACK'); throw error; }
  }
  state(owner: string): CaptureState | null {
    const row = this.db.prepare('SELECT state FROM owners WHERE owner=?').get(owner);
    return row === undefined ? null : JSON.parse(String(row.state)) as CaptureState;
  }
  capture(owner: string, enabled: boolean, cursors: SourceCursor[], evidence: Evidence[], gaps: string[]): void {
    this.transaction(() => {
      const previous = this.state(owner);
      if (!enabled && evidence.length) throw new Error('Cannot capture disabled history');
      const state: CaptureState = { enabled, epoch: previous === null ? 1 : previous.epoch + (previous.enabled === enabled ? 0 : 1),
        cursors, gaps: [...new Set([...(previous === null ? [] : previous.gaps), ...gaps])].slice(-100) };
      const pending = Number(this.db.prepare('SELECT count(*) AS n FROM queue WHERE owner=? AND processed=0').get(owner)!.n);
      let added = 0;
      for (const e of evidence) {
        const old = this.db.prepare('SELECT digest FROM evidence WHERE ref=?').get(e.ref);
        if (old !== undefined) { if (old.digest !== e.digest) throw new Error('Evidence integrity mismatch'); continue; }
        if (pending + ++added > MAX_PENDING_EVENTS) throw new Error('Historian backlog full; capture cursor has not advanced');
        this.db.prepare('INSERT INTO evidence VALUES(?,?,?)').run(e.ref, e.digest, JSON.stringify(e));
        this.db.prepare('INSERT INTO queue(owner,ref) VALUES(?,?)').run(owner, e.ref);
      }
      this.db.prepare('INSERT INTO owners VALUES(?,?) ON CONFLICT(owner) DO UPDATE SET state=excluded.state').run(owner, JSON.stringify(state));
      if (previous === null || JSON.stringify(previous.gaps) !== JSON.stringify(state.gaps)) this.db.exec('UPDATE projection SET dirty=1');
    });
  }
  batch(owner: string, limit: number): Batch | null {
    if (!Number.isSafeInteger(limit) || limit < 1 || limit > MAX_BATCH_EVENTS) throw new Error('Invalid batch limit');
    const state = this.state(owner);
    if (state === null || !state.enabled) return null;
    const rows = this.db.prepare('SELECT e.body FROM queue q JOIN evidence e ON e.ref=q.ref WHERE q.owner=? AND q.processed=0 ORDER BY q.seq LIMIT ?').all(owner, limit);
    const evidence: Evidence[] = []; let chars = 0;
    for (const row of rows) {
      const e = JSON.parse(String(row.body)) as Evidence;
      const size = JSON.stringify(e).length;
      if (evidence.length && chars + size > MAX_BATCH_CHARS) break;
      evidence.push(e); chars += size;
    }
    if (!evidence.length) return null;
    return { id: digest(JSON.stringify([owner, state.epoch, evidence.map(e => [e.ref, e.digest]), state.gaps])), owner, epoch: state.epoch, evidence, gaps: state.gaps };
  }
  beginAttempt(batch: Batch, model: WorkerModel, objective: string, contextDigest: string): Attempt {
    const state = this.state(batch.owner);
    if (state === null || !state.enabled || state.epoch !== batch.epoch) throw new Error('Cannot admit attempt outside enabled capture epoch');
    if (!/^[a-f0-9]{64}$/.test(contextDigest)) throw new Error('Invalid attempt context digest');
    const attempt: Attempt = { id: randomUUID(), owner: batch.owner, batchId: batch.id, contextDigest,
      provider: text(model.provider, 'provider', 200), model: text(model.id, 'model', 300), thinking: model.thinking,
      objective: text(objective, 'objective', 100), startedAt: new Date().toISOString(), endedAt: null,
      outcome: 'running', failure: null, durationMs: null, responseChars: null, usage: null };
    this.db.prepare('INSERT INTO attempts(id,owner,batch,outcome,body) VALUES(?,?,?,?,?)').run(attempt.id, attempt.owner, attempt.batchId, attempt.outcome, JSON.stringify(attempt));
    return attempt;
  }
  finishAttempt(id: string, finish: AttemptFinish): void {
    if (!['validated', 'failed', 'cancelled', 'interrupted'].includes(finish.outcome) ||
      (finish.failure !== null && !Object.hasOwn(FAILURE_MESSAGES, finish.failure)) ||
      (finish.durationMs !== null && (!Number.isFinite(finish.durationMs) || finish.durationMs < 0)) ||
      (finish.responseChars !== null && (!Number.isSafeInteger(finish.responseChars) || finish.responseChars < 0)) ||
      !Number.isFinite(Date.parse(finish.endedAt))) throw new Error('Invalid attempt completion');
    const usage = finish.usage === null ? null : { input: finish.usage.input, output: finish.usage.output,
      cacheRead: finish.usage.cacheRead, cacheWrite: finish.usage.cacheWrite, totalTokens: finish.usage.totalTokens };
    if (usage !== null && !Object.values(usage).every(value => Number.isFinite(value) && value >= 0)) throw new Error('Invalid attempt usage');
    const validation = finish.validation === undefined ? undefined : copyValidationDiagnostic(finish.validation);
    if (validation !== undefined && (finish.outcome !== 'failed' || finish.failure !== 'invalid-proposals')) {
      throw new Error('Invalid response validation diagnostic');
    }
    this.transaction(() => {
      const row = this.db.prepare("SELECT body FROM attempts WHERE id=? AND outcome='running'").get(id);
      if (row === undefined) throw new Error('Attempt missing or already finalized');
      const attempt = JSON.parse(String(row.body)) as Attempt;
      const completed: Attempt = { ...attempt, outcome: finish.outcome, endedAt: finish.endedAt, durationMs: finish.durationMs,
        failure: finish.failure, responseChars: finish.responseChars, usage };
      const body = validation === undefined ? completed : { ...completed, validation, validationSequence: this.nextValidationSequence() };
      this.db.prepare('UPDATE attempts SET outcome=?,body=? WHERE id=?').run(completed.outcome, JSON.stringify(body), id);
      if (validation !== undefined) this.db.prepare(`UPDATE attempts SET body=json_remove(body, '$.validation', '$.validationSequence') WHERE seq IN (
        SELECT seq FROM attempts WHERE ${HAS_VALIDATION_DIAGNOSTIC} ORDER BY ${VALIDATION_SEQUENCE} DESC LIMIT -1 OFFSET ?)
      `).run(MAX_RESPONSE_FAILURES);
    });
  }
  private nextValidationSequence(): number {
    // Receipt transactions serialize completions across the project; wall time and admission order need not.
    const value = this.db.prepare(`SELECT coalesce(max(${VALIDATION_SEQUENCE}), 0) + 1 AS next FROM attempts WHERE ${HAS_VALIDATION_DIAGNOSTIC}`).get()!.next;
    if (typeof value !== 'number' || !Number.isSafeInteger(value) || value < 1) throw new Error('Invalid response validation sequence');
    return value;
  }
  interruptAttempts(owner: string): void {
    // The caller must hold the session lease: a surviving process may still be draining.
    const endedAt = new Date().toISOString();
    for (const row of this.db.prepare("SELECT id FROM attempts WHERE owner=? AND outcome='running'").all(owner)) {
      this.finishAttempt(String(row.id), { outcome: 'interrupted', endedAt, durationMs: null, failure: null, responseChars: null, usage: null });
    }
  }
  attempts(owner: string, limit: number): Attempt[] {
    if (!Number.isSafeInteger(limit) || limit < 1 || limit > 100) throw new Error('Invalid attempt limit');
    return this.db.prepare('SELECT body FROM attempts WHERE owner=? ORDER BY seq DESC LIMIT ?').all(owner, limit).map(row => JSON.parse(String(row.body)) as Attempt);
  }
  recentResponseFailures(): ResponseFailureReceipt[] {
    return this.db.prepare(`SELECT body FROM attempts WHERE ${HAS_VALIDATION_DIAGNOSTIC} ORDER BY ${VALIDATION_SEQUENCE} DESC LIMIT ?`)
      .all(MAX_RESPONSE_FAILURES).map(row => JSON.parse(String(row.body)) as ResponseFailureReceipt);
  }
  attemptSummary(owner: string): AttemptSummary {
    const result: AttemptSummary = { total: 0, running: 0, validated: 0, failed: 0, cancelled: 0, interrupted: 0, recovered: 0 };
    for (const row of this.db.prepare('SELECT outcome,count(*) AS n FROM attempts WHERE owner=? GROUP BY outcome').all(owner)) {
      const outcome = String(row.outcome);
      if (outcome !== 'running' && outcome !== 'validated' && outcome !== 'failed' && outcome !== 'cancelled' && outcome !== 'interrupted') throw new Error('Invalid retained attempt outcome');
      result[outcome] = Number(row.n); result.total += Number(row.n);
    }
    result.recovered = Number(this.db.prepare("SELECT count(*) AS n FROM attempts a WHERE owner=? AND outcome='failed' AND EXISTS (SELECT 1 FROM attempts b WHERE b.owner=a.owner AND b.batch=a.batch AND b.seq>a.seq AND b.outcome='validated')").get(owner)!.n);
    return result;
  }
  pending(owner: string): number { return Number(this.db.prepare('SELECT count(*) AS n FROM queue WHERE owner=? AND processed=0').get(owner)!.n); }
  recent(limit: number): Revision[] {
    if (!Number.isSafeInteger(limit) || limit < 1 || limit > 100) throw new Error('Invalid episode limit');
    return this.db.prepare('SELECT body FROM revisions r WHERE revision=(SELECT max(revision) FROM revisions x WHERE x.episode=r.episode) ORDER BY seq DESC LIMIT ?').all(limit).map(row => JSON.parse(String(row.body)) as Revision);
  }
  hasEpisode(): boolean { return this.db.prepare('SELECT EXISTS(SELECT 1 FROM revisions) AS present').get()!.present === 1; }
  latest(): Revision[] {
    return this.db.prepare('SELECT body FROM revisions r WHERE revision=(SELECT max(revision) FROM revisions x WHERE x.episode=r.episode) ORDER BY seq DESC').all().map(row => JSON.parse(String(row.body)) as Revision);
  }
  episodeRevision(episodeId: string, revision: number | null): EpisodeRevision | null {
    // One statement, so that the latest number and the revision are of one state of the journal.
    const row = this.db.prepare(`SELECT head.latest AS latest, r.body AS body FROM (SELECT max(revision) AS latest FROM revisions WHERE episode=?) head
      LEFT JOIN revisions r ON r.episode=? AND r.revision=coalesce(?, head.latest)`).get(episodeId, episodeId, revision)!;
    if (row.latest === null) return null;
    return { latest: Number(row.latest), revision: row.body === null ? null : JSON.parse(String(row.body)) as Revision };
  }
  lastSequence(): number { return Number(this.db.prepare('SELECT coalesce(max(seq), 0) AS last FROM revisions').get()!.last); }
  episodeHeads(session: string | null): EpisodeHead[] {
    // The latest revision of each episode is found in the index of (episode, revision), so only those revisions' bodies are read.
    // A session is in the body alone: its episodes are found by reading every revision.
    const ofSession = session === null ? '' : "WHERE r.episode IN (SELECT episode FROM revisions WHERE json_extract(body,'$.owner')=?)";
    // A member that is no JSON string is no text: json_extract would hand an object over as its JSON.
    const member = (name: string): string => `CASE WHEN json_type(r.body,'$.${name}')='text' THEN json_extract(r.body,'$.${name}') END AS ${name}`;
    const rows = this.db.prepare(`SELECT r.episode AS episode, r.revision AS revision, ${member('title')}, ${member('kind')}, ${member('status')}, ${member('recordedAt')}
      FROM (SELECT episode, max(revision) AS revision FROM revisions GROUP BY episode) head JOIN revisions r ON r.episode=head.episode AND r.revision=head.revision
      ${ofSession} ORDER BY r.seq DESC`).all(...(session === null ? [] : [session]));
    return rows.map(row => ({ episodeId: retained.text(row.episode), title: retained.text(row.title), kind: retained.choice(row.kind, EPISODE_KINDS),
      status: retained.choice(row.status, EPISODE_STATUSES), revision: retained.number(row.revision), recordedAt: retained.instant(row.recordedAt) }));
  }
  revisions(episodeId: string): Revision[] {
    return this.db.prepare('SELECT body FROM revisions WHERE episode=? ORDER BY revision DESC').all(episodeId).map(row => retainedRevision(String(row.body)));
  }
  evidenceSource(ref: string): EvidenceSource {
    // The body is read inside SQLite: the text of the evidence is never brought into the process. A member that is
    // no JSON string is no source: json_extract would hand an object over as its JSON, with whatever it holds.
    const member = (name: string): string => `CASE WHEN json_type(body,'$.${name}')='text' THEN json_extract(body,'$.${name}') END AS ${name}`;
    const row = this.db.prepare(`SELECT ${member('at')}, ${member('actor')}, ${member('nativeSessionId')} FROM evidence WHERE ref=?`).get(ref);
    if (row === undefined) throw new Error('Journal evidence unavailable');
    const source: EvidenceSource = { at: text(row.at, 'evidence time', 100), actor: text(row.actor, 'evidence actor', 2000), session: text(row.nativeSessionId, 'evidence session', 200) };
    if (!Number.isFinite(Date.parse(source.at))) throw new Error('Invalid evidence time');
    return source;
  }
  commit(batch: Batch, proposals: Proposal[], meta: ReceiptMeta): Revision[] {
    return this.transaction(() => {
      const prior = this.db.prepare('SELECT body FROM commits WHERE id=?').get(batch.id);
      if (prior !== undefined) return (JSON.parse(String(prior.body)) as { revisions: Revision[] }).revisions;
      const state = this.state(batch.owner);
      if (state === null || !state.enabled || state.epoch !== batch.epoch) throw new Error('Historian disabled or capture epoch changed');
      for (const e of batch.evidence) {
        const row = this.db.prepare('SELECT e.digest,q.processed FROM queue q JOIN evidence e ON e.ref=q.ref WHERE q.owner=? AND q.ref=?').get(batch.owner, e.ref);
        if (row === undefined || row.digest !== e.digest || row.processed !== 0) throw new Error('Batch evidence changed or already consumed');
      }
      const allowed = new Set(batch.evidence.map(e => e.ref));
      for (const row of this.db.prepare('SELECT body FROM revisions').all()) {
        const revision = JSON.parse(String(row.body)) as Revision;
        for (const claim of revision.claims) for (const ref of claim.evidence) allowed.add(ref);
      }
      const validated = validateProposals(proposals, allowed);
      const revisions = validated.map(p => {
        const episodeId = p.episodeId === null ? randomUUID() : p.episodeId;
        const current = this.db.prepare('SELECT max(revision) AS n FROM revisions WHERE episode=?').get(episodeId)!.n;
        if ((current === null ? 0 : Number(current)) !== p.expectedRevision || (p.episodeId !== null && current === null)) throw new Error('Episode revision conflict; retry with current journal');
        const revision: Revision = { episodeId, revision: p.expectedRevision + 1, owner: batch.owner, recordedAt: new Date().toISOString(),
          title: redact(p.title), kind: p.kind, status: p.status, claims: p.claims.map(c => ({ ...c, text: redact(c.text) })) };
        this.db.prepare('INSERT INTO revisions(episode,revision,body) VALUES(?,?,?)').run(episodeId, revision.revision, JSON.stringify(revision));
        if (meta.chronicle !== undefined) {
          const refs = [...new Set(revision.claims.flatMap(claim => claim.evidence))];
          const evidence = refs.map(ref => {
            const row = this.db.prepare('SELECT body FROM evidence WHERE ref=?').get(ref);
            if (row === undefined || row.body === null) throw new Error('Summary evidence unavailable');
            return JSON.parse(String(row.body)) as Evidence;
          });
          const journalId = String(this.db.prepare('SELECT journal FROM identity').get()!.journal);
          const document = summaryDocument(journalId, projectDisplayName(String(this.db.prepare('SELECT project FROM identity').get()!.project)), revision, meta, evidence, batch.gaps);
          this.db.prepare('INSERT INTO chronicle_outbox(request,target,binding,episode,document) VALUES(?,?,?,?,?)').run(randomUUID(), chronicleTarget(meta.chronicle), JSON.stringify(meta.chronicle), episodeId, JSON.stringify(document));
        }
        return revision;
      });
      const retained = new Set(validated.flatMap(p => p.claims.flatMap(c => c.evidence)));
      for (const e of batch.evidence) {
        this.db.prepare('UPDATE queue SET processed=1 WHERE owner=? AND ref=?').run(batch.owner, e.ref);
        if (!retained.has(e.ref)) this.db.prepare('UPDATE evidence SET body=NULL WHERE ref=?').run(e.ref);
      }
      const identity = { ...batch, evidence: batch.evidence.map(e => ({ ref: e.ref, digest: e.digest })) };
      this.db.prepare('INSERT INTO commits VALUES(?,?)').run(batch.id, JSON.stringify({ batch: identity, revisions, meta, recordedAt: new Date().toISOString() }));
      this.db.exec('UPDATE projection SET dirty=1');
      return revisions;
    });
  }
  nextChronicle(binding: ChronicleBinding): ChroniclePending | null {
    const row = this.db.prepare(`SELECT o.*,h.revision AS head,h.session FROM chronicle_outbox o
      LEFT JOIN chronicle_heads h ON h.target=o.target AND h.episode=o.episode
      WHERE o.target=? AND o.receipt IS NULL AND o.stopped=0 AND o.attempts<? AND NOT EXISTS
        (SELECT 1 FROM chronicle_outbox prior WHERE prior.target=o.target AND prior.episode=o.episode AND prior.seq<o.seq AND prior.receipt IS NULL)
      ORDER BY o.seq LIMIT 1`).get(chronicleTarget(binding), CHRONICLE_MAX_ATTEMPTS);
    if (row === undefined) return null;
    const expectedRevision = row.head === null ? 0 : Number(row.head);
    if (row.expected !== null && row.expected !== expectedRevision) throw new Error('Chronicle source head invariant violated');
    return { requestId: String(row.request), binding: JSON.parse(String(row.binding)) as ChronicleBinding,
      document: JSON.parse(String(row.document)) as ChroniclePending['document'], expectedRevision,
      sessionId: row.session === null ? null : String(row.session), payload: row.payload === null ? null : String(row.payload), attempts: Number(row.attempts) };
  }
  prepareChronicle(requestId: string, payload: string, expectedRevision: number): void {
    this.transaction(() => {
      const row = this.db.prepare('SELECT * FROM chronicle_outbox WHERE request=? AND receipt IS NULL').get(requestId);
      if (row === undefined) throw new Error('Chronicle pending request missing');
      if (row.payload !== null && (row.payload !== payload || row.expected !== expectedRevision)) throw new Error('Chronicle immutable payload changed');
      const head = this.db.prepare('SELECT revision FROM chronicle_heads WHERE target=? AND episode=?').get(String(row.target), String(row.episode));
      if ((head === undefined ? 0 : Number(head.revision)) !== expectedRevision) throw new Error('Chronicle source head changed');
      this.db.prepare('UPDATE chronicle_outbox SET expected=?,payload=? WHERE request=?').run(expectedRevision, payload, requestId);
    });
  }
  attemptChronicle(requestId: string): void {
    const result = this.db.prepare('UPDATE chronicle_outbox SET attempts=attempts+1 WHERE request=? AND receipt IS NULL AND stopped=0 AND payload IS NOT NULL AND attempts<?').run(requestId, CHRONICLE_MAX_ATTEMPTS);
    if (result.changes !== 1) throw new Error('Chronicle request cannot be attempted');
  }
  failChronicle(requestId: string, code: string): void {
    if (!/^[a-z][a-z0-9-]{0,63}$/.test(code)) throw new Error('Invalid Chronicle error code');
    const retryable = code === 'network-failed' || /^http-(408|429|5[0-9]{2})$/.test(code);
    this.db.prepare('UPDATE chronicle_outbox SET error=?,stopped=? WHERE request=? AND receipt IS NULL').run(code, retryable ? 0 : 1, requestId);
  }
  ackChronicle(requestId: string, receipt: ChronicleReceipt): void {
    this.transaction(() => {
      const row = this.db.prepare('SELECT * FROM chronicle_outbox WHERE request=?').get(requestId);
      if (row === undefined || receipt.requestId !== requestId || row.expected === null || receipt.revision !== Number(row.expected) + 1) throw new Error('Invalid Chronicle receipt');
      if (row.receipt !== null) {
        if (row.receipt !== JSON.stringify(receipt)) throw new Error('Changed Chronicle receipt');
        return;
      }
      const head = this.db.prepare('SELECT * FROM chronicle_heads WHERE target=? AND episode=?').get(String(row.target), String(row.episode));
      if ((head === undefined ? 0 : Number(head.revision)) !== row.expected || (head !== undefined && head.session !== receipt.sessionId)) throw new Error('Invalid Chronicle receipt source');
      this.db.prepare('INSERT INTO chronicle_heads VALUES(?,?,?,?) ON CONFLICT(target,episode) DO UPDATE SET revision=excluded.revision').run(String(row.target), String(row.episode), receipt.revision, receipt.sessionId);
      this.db.prepare('UPDATE chronicle_outbox SET receipt=?,error=NULL WHERE request=?').run(JSON.stringify(receipt), requestId);
    });
  }
  retryChronicle(binding: ChronicleBinding): void {
    this.db.prepare('UPDATE chronicle_outbox SET attempts=0,stopped=0,error=NULL WHERE target=? AND receipt IS NULL').run(chronicleTarget(binding));
  }
  chronicleStatus(binding: ChronicleBinding | null): ChronicleStatus {
    const target = binding === null ? '' : chronicleTarget(binding);
    const count = (where: string): number => Number(this.db.prepare(`SELECT count(*) AS n FROM chronicle_outbox WHERE ${where}`).get(target)!.n);
    const error = this.db.prepare('SELECT error FROM chronicle_outbox WHERE target=? AND receipt IS NULL AND error IS NOT NULL ORDER BY seq DESC LIMIT 1').get(target);
    return { pending: count('target=? AND receipt IS NULL'), stopped: Number(this.db.prepare('SELECT count(*) AS n FROM chronicle_outbox WHERE target=? AND receipt IS NULL AND (stopped=1 OR attempts>=?)').get(target, CHRONICLE_MAX_ATTEMPTS)!.n),
      acknowledged: count('target=? AND receipt IS NOT NULL'), otherDestinations: count('target<>? AND receipt IS NULL'), error: error === undefined ? null : String(error.error) };
  }
  render(): string {
    const lines = ['# Historian project journal', '', 'Historical observations, not current external state. All revisions retained.', ''];
    lines.push('## Capture coverage', '', 'Most recent 100 distinct coverage notices per session; older notices may be omitted.', '');
    for (const row of this.db.prepare('SELECT owner,state FROM owners ORDER BY owner').all()) {
      const state = JSON.parse(String(row.state)) as CaptureState;
      for (const gap of state.gaps) lines.push(`- Session ${row.owner}: ${gap}`);
    }
    lines.push('');
    const evidence = this.db.prepare('SELECT body FROM evidence WHERE ref=?');
    for (const row of this.db.prepare('SELECT body FROM revisions ORDER BY seq').all()) {
      const r = JSON.parse(String(row.body)) as Revision;
      lines.push(`## ${r.title} — ${r.status}`, '', `Episode ${r.episodeId}, revision ${r.revision}; recorded ${r.recordedAt}; session ${r.owner}`, '');
      for (const claim of r.claims) {
        lines.push(`### ${claim.section} (${claim.basis})`, '', claim.text, '');
        for (const ref of claim.evidence) {
          const source = evidence.get(ref);
          if (source === undefined || source.body === null) throw new Error('Journal evidence unavailable');
          const e = JSON.parse(String(source.body)) as Evidence;
          lines.push(`- Evidence ${ref}: ${e.at}, ${e.actor}, session ${e.nativeSessionId}, entry ${e.entryId}, SHA-256 ${e.digest}`);
          for (const gap of e.gaps) lines.push(`  - Coverage: ${gap}`);
        }
        lines.push('');
      }
    }
    return lines.join('\n');
  }
  publishMarkdown(): void {
    if (this.path === ':memory:') return;
    const path = join(dirname(this.path), 'journal.md');
    const snapshot = this.transaction(() => {
      const row = this.db.prepare('SELECT dirty,generation FROM projection WHERE id=1').get()!;
      if (row.dirty === 0 && existsSync(path)) return null;
      return { generation: row.generation, markdown: this.render() };
    }, 'DEFERRED');
    if (snapshot === null) return;
    const temporary = `${path}.${randomUUID()}.tmp`;
    const fd = openSync(temporary, 'wx', 0o600);
    let renamed = false;
    try {
      try { writeFileSync(fd, snapshot.markdown); } finally { closeSync(fd); }
      // Only the conditional mark and rename need the writer. A superseded render leaves
      // the newer publication or its pending work for the next reconciliation intact.
      this.transaction(() => {
        if (this.db.prepare('UPDATE projection SET dirty=0 WHERE id=1 AND generation=?').run(snapshot.generation).changes === 0) return;
        renameSync(temporary, path);
        renamed = true;
      });
    } catch (error) {
      if (!renamed) {
        try { unlinkSync(temporary); }
        catch (cleanup) { throw new AggregateError([error, cleanup], `Historian projection failed; cleanup failed for ${temporary}`); }
      }
      throw error;
    }
    if (!renamed) unlinkSync(temporary);
  }
  close(): void { if (!this.closed) { this.closed = true; this.db.close(); } }
}
