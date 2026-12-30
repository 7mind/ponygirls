import { useEffect, useState } from 'react';
import { ActivityJobScope } from '../api.ts';
import { addMetadataFilter } from '../expression.ts';
import { formatRoute } from '../router.ts';
import { jobsRouteFor } from './state.ts';

export interface WindowBucket {
  readonly label: string;
  readonly done: number;
  readonly queued: number;
}
export interface ActiveJobSlot {
  readonly jobId: string;
  readonly project: string;
  readonly completedWindows: number;
  readonly totalWindows: number | null;
  readonly bulk: boolean;
}
export interface ProvenanceRow {
  readonly model: string;
  readonly count: number;
}
export interface FailureGroup {
  readonly stage: string;
  readonly error: string;
  readonly count: number;
}
export interface IndexingProgressData {
  readonly owner: string;
  readonly sessions: {
    readonly total: number;
    readonly indexedCurrent: number;
    readonly olderProfile: number;
    readonly awaiting: number;
    readonly queued: number;
    readonly running: number;
    readonly failed: number;
    readonly orphaned: number;
  };
  readonly annotation: {
    readonly servingModel: string;
    readonly servingRevision: string;
    readonly servingPolicy: string;
    readonly profileIdentity: string;
    readonly slots: number;
    readonly claimOrder: string;
    readonly bulkLanes: number;
    readonly largeLanes: number;
    readonly provenance: readonly ProvenanceRow[];
    readonly windowBuckets: readonly WindowBucket[];
    readonly knownWindowsCompleted: number;
    readonly knownWindowsTotal: number;
    readonly activeJobs: readonly ActiveJobSlot[];
  };
  readonly tagging: {
    readonly totalPassages: number;
    readonly taggedSessions: number;
    readonly totalTags: number;
  };
  readonly embedding: {
    readonly model: string;
    readonly revision: string;
    readonly embeddedPieces: number;
    readonly pendingPieces: number;
    readonly waitingSessions: number;
  };
  readonly failures: readonly FailureGroup[];
}

function pct(part: number, whole: number): string {
  return whole <= 0 ? '0%' : `${(100 * part / whole).toFixed(1)}%`;
}
function share(part: number, whole: number): string {
  return whole <= 0 ? '0%' : `${(100 * part / whole).toFixed(2)}%`;
}
function shortProject(path: string): string {
  if (!path) return '—';
  const parts = path.split('/').filter(Boolean);
  return parts.length <= 2 ? path : parts.slice(-2).join('/');
}

function WindowHistogram({ buckets }: { buckets: readonly WindowBucket[] }) {
  const maxV = Math.max(1, ...buckets.map(b => b.done + b.queued));
  const width = 480;
  const height = 148;
  const padL = 12;
  const padB = 24;
  const padT = 16;
  const plotH = height - padB - padT;
  const colW = (width - padL * 2) / Math.max(1, buckets.length);
  const barW = Math.min(44, colW * 0.56);
  return (
    <svg className="pipeline-hist" viewBox={`0 0 ${width} ${height}`} role="img" aria-label="Windows per session distribution">
      {buckets.map((b, i) => {
        const cx = padL + i * colW + colW / 2;
        const x = cx - barW / 2;
        const hDone = (b.done / maxV) * plotH;
        const hQueued = (b.queued / maxV) * plotH;
        const yQueued = padT + plotH - hDone - hQueued;
        const yDone = padT + plotH - hDone;
        const total = b.done + b.queued;
        return (
          <g key={b.label}>
            <rect x={x} y={yQueued} width={barW} height={hQueued} rx={3} className="pipeline-hist-queued" />
            <rect x={x} y={yDone} width={barW} height={hDone} rx={3} className="pipeline-hist-done" />
            <text x={cx} y={Math.max(11, yQueued - 4)} textAnchor="middle" className="pipeline-hist-num">{total.toLocaleString()}</text>
            <text x={cx} y={height - 6} textAnchor="middle" className="pipeline-hist-label">{b.label}</text>
          </g>
        );
      })}
    </svg>
  );
}

export function IndexingPipeline({ ownerId, refreshKey }: { ownerId: string; refreshKey: string }) {
  const [data, setData] = useState<IndexingProgressData | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    const controller = new AbortController();
    fetch('/api/indexing/v1/progress', { credentials: 'same-origin', signal: controller.signal })
      .then(async res => {
        if (res.status === 404) { setError(null); return null; }
        if (!res.ok) throw new Error(`HTTP ${res.status}`);
        return (await res.json()) as IndexingProgressData;
      })
      .then(json => {
        if (json !== null && json.owner === ownerId) { setData(json); setError(null); }
      })
      .catch(err => {
        if (err instanceof Error && err.name === 'AbortError') return;
        setError(err instanceof Error ? err.message : 'failed to load indexing progress');
      });
    return () => controller.abort();
  }, [ownerId, refreshKey]);

  if (error !== null && data === null) {
    return <div className="notice notice-danger" role="alert"><div>Indexing progress unavailable: {error}</div></div>;
  }
  if (data === null) return null;

  const { sessions, annotation, tagging, embedding, failures } = data;
  const provTotal = annotation.provenance.reduce((acc, r) => acc + r.count, 0);
  const olderQueued = Math.min(sessions.olderProfile, sessions.awaiting);
  const newAwaiting = Math.max(0, sessions.awaiting - olderQueued);
  const totalPieces = embedding.embeddedPieces + embedding.pendingPieces;
  const failedLink = formatRoute(jobsRouteFor(addMetadataFilter('', 'status', 'failed'), ActivityJobScope.Current));

  return (
    <div className="stack-lg pipeline-root" data-section="indexing-pipeline">
      {/* Stage 1: Sessions */}
      <section className="card" aria-labelledby="pipeline-sessions">
        <div className="card-head">
          <h2 id="pipeline-sessions">1 · Sessions ({sessions.total.toLocaleString()})</h2>
          <span className="xs muted">{pct(sessions.indexedCurrent, sessions.total)} indexed at current profile · owner: {data.owner}</span>
        </div>
        <div className="card-body stack">
          <div className="tiles pipeline-tiles">
            <div className="tile">
              <span className="tile-label">Indexed (current)</span>
              <span className="tile-value">{sessions.indexedCurrent.toLocaleString()}</span>
              <span className="tile-note">{pct(sessions.indexedCurrent, sessions.total)} at head &amp; target profile</span>
            </div>
            <div className="tile">
              <span className="tile-label">Awaiting indexing</span>
              <span className="tile-value">{sessions.awaiting.toLocaleString()}</span>
              <span className="tile-note">{sessions.running.toLocaleString()} running · {sessions.queued.toLocaleString()} queued ({sessions.olderProfile.toLocaleString()} searchable on older profile)</span>
            </div>
            <a className={`tile ${sessions.failed > 0 ? 'tile-danger' : ''}`} href={failedLink}>
              <span className="tile-label">Errored / stuck</span>
              <span className="tile-value">{sessions.failed.toLocaleString()}</span>
              <span className="tile-note">{sessions.orphaned === 0 ? '0 orphaned without a job' : `${sessions.orphaned.toLocaleString()} orphaned without a job`}</span>
            </a>
          </div>
          <div className="bar" role="img" aria-label={`Sessions: ${sessions.indexedCurrent} indexed, ${olderQueued} older profile queued, ${newAwaiting} awaiting, ${sessions.failed} failed`}>
            <span className="bar-ok" ref={el => { if (el) el.style.setProperty('width', share(sessions.indexedCurrent, sessions.total)); }} />
            <span className="bar-run" ref={el => { if (el) el.style.setProperty('width', share(olderQueued, sessions.total)); }} />
            <span className="bar-queue" ref={el => { if (el) el.style.setProperty('width', share(newAwaiting, sessions.total)); }} />
            <span className="bar-fail" ref={el => { if (el) el.style.setProperty('width', share(sessions.failed, sessions.total)); }} />
          </div>
          <div className="legend">
            <span className="status status-ok">Indexed current: {sessions.indexedCurrent.toLocaleString()}</span>
            <span className="status status-info">Older profile (queued): {olderQueued.toLocaleString()}</span>
            <span className="status">Awaiting (new): {newAwaiting.toLocaleString()}</span>
            <span className="status status-danger">Failed: {sessions.failed.toLocaleString()}</span>
          </div>
        </div>
      </section>

      {/* Stage 2: Annotation & Tagging */}
      <div className="grid-2">
        <section className="card" aria-labelledby="pipeline-annotation">
          <div className="card-head">
            <h2 id="pipeline-annotation">2 · Annotation &amp; Tagging</h2>
            <span className="xs muted">{annotation.slots} lanes · {annotation.claimOrder}</span>
          </div>
          <div className="card-body stack">
            <dl className="pipeline-dl">
              <dt>Serving model</dt><dd><strong>{annotation.servingModel}</strong></dd>
              <dt>Revision</dt><dd className="mono xs">{annotation.servingRevision}</dd>
              <dt>Policy</dt><dd className="mono xs">{annotation.servingPolicy}</dd>
              <dt>Index profile</dt><dd className="mono xs">{annotation.profileIdentity}</dd>
              <dt>Tag coverage</dt>
              <dd className="small">
                <strong>{tagging.taggedSessions.toLocaleString()}</strong> / {sessions.indexedCurrent.toLocaleString()} indexed sessions tagged ({pct(tagging.taggedSessions, sessions.indexedCurrent)}) · {tagging.totalTags.toLocaleString()} tags across {tagging.totalPassages.toLocaleString()} passages
              </dd>
            </dl>
            {annotation.provenance.length > 0 && (
              <div className="stack-sm">
                <div className="row row-between small">
                  <span className="muted">Published generations by annotator</span>
                  <span className="muted">{provTotal.toLocaleString()}</span>
                </div>
                <div className="bar" role="img" aria-label="Published generations by annotator">
                  {annotation.provenance.map((p, i) => (
                    <span
                      key={p.model}
                      className={i === 0 ? 'bar-ok' : 'bar-run'}
                      ref={el => { if (el) el.style.setProperty('width', share(p.count, provTotal)); }}
                    />
                  ))}
                </div>
                <div className="legend">
                  {annotation.provenance.map((p, i) => (
                    <span key={p.model} className={`status ${i === 0 ? 'status-ok' : 'status-info'}`}>
                      {p.model}: {p.count.toLocaleString()}
                    </span>
                  ))}
                </div>
              </div>
            )}
          </div>
        </section>

        <section className="card" aria-labelledby="pipeline-windows">
          <div className="card-head">
            <h2 id="pipeline-windows">Windows per session</h2>
            <span className="xs muted">{annotation.knownWindowsCompleted.toLocaleString()} / {annotation.knownWindowsTotal.toLocaleString()} known windows</span>
          </div>
          <div className="card-body stack-sm">
            <WindowHistogram buckets={annotation.windowBuckets} />
            <div className="legend">
              <span className="status status-ok">Complete</span>
              <span className="status status-info">Queued / Running</span>
            </div>
            {annotation.activeJobs.length > 0 && (
              <div className="pipeline-lanes">
                {annotation.activeJobs.slice(0, 4).map(job => (
                  <div key={job.jobId} className="pipeline-lane">
                    <div className="row row-between xs">
                      <strong className="truncate">{shortProject(job.project)}</strong>
                      <span className="muted">{job.bulk ? 'bulk' : 'interactive'}</span>
                    </div>
                    <div className="bar pipeline-mini-bar">
                      <span
                        className="bar-run"
                        ref={el => {
                          if (el) el.style.setProperty('width', job.totalWindows ? share(job.completedWindows, job.totalWindows) : '0%');
                        }}
                      />
                    </div>
                    <span className="xs muted">{job.totalWindows ? `Window ${job.completedWindows} / ${job.totalWindows}` : `Window ${job.completedWindows}`}</span>
                  </div>
                ))}
              </div>
            )}
          </div>
        </section>
      </div>

      {/* Stage 3: Embedding & Actionable Failures */}
      <div className="grid-2">
        <section className="card" aria-labelledby="pipeline-embedding">
          <div className="card-head">
            <h2 id="pipeline-embedding">3 · Embedding</h2>
            <span className="xs muted">{embedding.model}</span>
          </div>
          <div className="card-body stack">
            <div className="bar" role="img" aria-label={`Embedding pieces: ${embedding.embeddedPieces} current, ${embedding.pendingPieces} older profile`}>
              <span className="bar-ok" ref={el => { if (el) el.style.setProperty('width', share(embedding.embeddedPieces, totalPieces)); }} />
              <span className="bar-queue" ref={el => { if (el) el.style.setProperty('width', share(embedding.pendingPieces, totalPieces)); }} />
            </div>
            <div className="legend">
              <span className="status status-ok">Embedded (current): {embedding.embeddedPieces.toLocaleString()} pieces</span>
              <span className="status">Older profile: {embedding.pendingPieces.toLocaleString()} pieces</span>
              <span className="status status-info">Awaiting annotation: {embedding.waitingSessions.toLocaleString()} sessions</span>
            </div>
          </div>
        </section>

        <section className="card" aria-labelledby="pipeline-failures">
          <div className="card-head">
            <h2 id="pipeline-failures">Failed jobs by reason</h2>
            {failures.length > 0 && <a className="btn btn-sm btn-ghost" href={failedLink}>Inspect failed</a>}
          </div>
          <div className="card-body">
            {failures.length === 0 ? (
              <p className="small muted">No failed head jobs for {data.owner}.</p>
            ) : (
              <table className="table table-static table-inset" aria-label="Failed jobs by reason">
                <thead><tr><th scope="col">Stage</th><th scope="col">Error</th><th scope="col" className="col-num">Jobs</th></tr></thead>
                <tbody>
                  {failures.map(f => (
                    <tr key={`${f.stage}:${f.error}`}>
                      <td>{f.stage}</td>
                      <td className="mono xs">{f.error}</td>
                      <td className="col-num"><a className="status-danger" href={failedLink}>{f.count.toLocaleString()}</a></td>
                    </tr>
                  ))}
                </tbody>
              </table>
            )}
          </div>
        </section>
      </div>
    </div>
  );
}
